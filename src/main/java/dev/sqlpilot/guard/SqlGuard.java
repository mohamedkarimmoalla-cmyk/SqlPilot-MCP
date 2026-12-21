package dev.sqlpilot.guard;

import dev.sqlpilot.guard.SqlTokenizer.Token;
import dev.sqlpilot.guard.SqlTokenizer.Type;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Garde SQL : n'accepte qu'UNE requête de lecture (SELECT / WITH) et refuse tout ce qui peut écrire, changer
 * l'état du serveur, lire des fichiers ou sortir des schémas autorisés.
 *
 * <p>C'est une défense en profondeur, PAS la barrière principale : la vraie protection est côté base de données
 * (rôle en lecture seule, vues sans colonnes sensibles, statement_timeout). Le garde réduit la surface d'attaque
 * et renvoie au modèle des messages d'erreur exploitables pour qu'il corrige sa requête.
 */
public final class SqlGuard {

    private static final int MAX_LENGTH = 10_000;

    /** Mots-clés qui n'ont aucune raison d'apparaître dans une lecture (écriture, DDL, session, SELECT INTO…). */
    private static final Set<String> FORBIDDEN = Set.of(
            "insert", "update", "delete", "merge", "drop", "alter", "create", "truncate", "grant", "revoke",
            "copy", "call", "do", "execute", "prepare", "set", "reset", "vacuum", "lock", "listen", "notify",
            "explain", "into", "returning", "begin", "commit", "rollback", "savepoint", "declare", "load", "table");

    private static final Set<String> FORBIDDEN_FUNCTIONS = Set.of(
            "set_config", "nextval", "setval", "lastval", "currval", "query_to_xml", "query_to_xml_and_xmlschema",
            "table_to_xml", "table_to_xml_and_xmlschema", "database_to_xml", "schema_to_xml", "cursor_to_xml");

    private static final Set<String> ALLOWED_PG_FUNCTIONS = Set.of("pg_size_pretty", "pg_typeof");

    private static final Set<String> ALIAS_STOP = Set.of(
            "where", "group", "order", "having", "limit", "offset", "union", "intersect", "except", "window",
            "fetch", "for", "join", "inner", "left", "right", "full", "cross", "natural", "on", "using", "lateral",
            "tablesample", "as", "select", "with", "from", "values");

    private static final Set<String> FROM_END = Set.of(
            "where", "group", "order", "having", "limit", "offset", "union", "intersect", "except", "window", "fetch", "for");

    private final Set<String> allowedSchemas;

    /** @param allowedSchemas schémas lisibles (comparés sans tenir compte de la casse) ; vide = pas de contrôle de schéma */
    public SqlGuard(Set<String> allowedSchemas) {
        Set<String> s = new HashSet<>();
        allowedSchemas.forEach(x -> s.add(x.toLowerCase(Locale.ROOT)));
        this.allowedSchemas = Set.copyOf(s);
    }

    public GuardResult check(String sql) throws GuardException {
        if (sql == null || sql.isBlank()) throw new GuardException("vide", "La requête est vide.");
        if (sql.length() > MAX_LENGTH) throw new GuardException("trop-longue", "Requête trop longue (max " + MAX_LENGTH + " caractères).");

        List<Token> tokens = new ArrayList<>(SqlTokenizer.tokenize(sql));
        if (!tokens.isEmpty() && tokens.get(tokens.size() - 1).isPunct(';')) tokens.remove(tokens.size() - 1);
        if (tokens.isEmpty()) throw new GuardException("vide", "La requête est vide.");
        for (Token t : tokens) {
            if (t.isPunct(';')) throw new GuardException("multi-instructions", "Une seule instruction est autorisée : retire le « ; » intermédiaire.");
        }

        Token first = tokens.get(0);
        if (!(first.isWord("select") || first.isWord("with"))) {
            throw new GuardException("lecture-seule", "Seules les requêtes SELECT (ou WITH … SELECT) sont autorisées.");
        }
        checkParentheses(tokens);
        checkKeywordsAndFunctions(tokens);
        Set<String> tables = new LinkedHashSet<>();
        checkSchemas(tokens, tables);
        return new GuardResult(sql.strip().replaceAll(";\\s*$", ""), tables);
    }

    // ---------------------------------------------------------------- règles élémentaires

    private static void checkParentheses(List<Token> tokens) throws GuardException {
        int depth = 0;
        for (Token t : tokens) {
            if (t.isPunct('(')) depth++;
            if (t.isPunct(')') && --depth < 0) throw new GuardException("parentheses", "Parenthèse fermante en trop.");
        }
        if (depth != 0) throw new GuardException("parentheses", "Parenthèse non refermée.");
    }

    private static void checkKeywordsAndFunctions(List<Token> tokens) throws GuardException {
        for (int i = 0; i < tokens.size(); i++) {
            Token t = tokens.get(i);
            if (t.type() == Type.QUOTED) {
                String q = t.lower();
                if (q.equals("pg_catalog") || q.equals("information_schema")) throw catalog();
                continue;
            }
            if (t.type() != Type.WORD) continue;
            String w = t.lower();
            if (FORBIDDEN.contains(w)) {
                throw new GuardException("mot-cle-interdit", "Mot-clé interdit : « " + w.toUpperCase(Locale.ROOT)
                        + " ». Seule la lecture est permise (si c'est un nom de colonne, mets-le entre guillemets doubles).");
            }
            if (w.equals("for") && i + 1 < tokens.size()) {
                String next = tokens.get(i + 1).lower();
                if (tokens.get(i + 1).type() == Type.WORD && (next.equals("share") || next.equals("no") || next.equals("key"))) {
                    throw new GuardException("verrouillage", "Les verrous de lignes (FOR SHARE / FOR NO KEY UPDATE…) sont interdits.");
                }
            }
            if (w.equals("pg_catalog") || w.equals("information_schema")) throw catalog();
            boolean call = i + 1 < tokens.size() && tokens.get(i + 1).isPunct('(');
            boolean dangerous = FORBIDDEN_FUNCTIONS.contains(w) || w.startsWith("lo_") || w.startsWith("dblink");
            boolean pgInternal = w.startsWith("pg_") && !ALLOWED_PG_FUNCTIONS.contains(w);
            if (pgInternal) {
                throw new GuardException("pg-interne", "Les objets internes « pg_* » sont interdits (« " + w + " »).");
            }
            if (call && dangerous) {
                throw new GuardException("fonction-interdite", "Fonction interdite : « " + w + " » (effets de bord, accès fichiers ou exécution dynamique).");
            }
        }
    }

    private static GuardException catalog() {
        return new GuardException("catalogue", "L'accès au catalogue système (pg_catalog, information_schema) est interdit : "
                + "utilise l'outil describe_table pour connaître la structure.");
    }

    // ---------------------------------------------------------------- schémas et alias

    private static final class Scope {
        boolean inFrom;
        boolean expectTable;
    }

    /**
     * Passe 1 : repère les références de tables (après FROM / JOIN / virgule d'un FROM), vérifie leur schéma,
     * et collecte les noms visibles (tables, alias, CTE). Passe 2 : toute autre référence qualifiée « x.y »
     * doit partir d'un nom connu ou d'un schéma autorisé.
     */
    private void checkSchemas(List<Token> tokens, Set<String> tables) throws GuardException {
        if (allowedSchemas.isEmpty()) return;
        Set<String> names = new HashSet<>();
        Set<Integer> tableRefTokens = new HashSet<>();
        Deque<Scope> scopes = new ArrayDeque<>();
        scopes.push(new Scope());

        for (int i = 0; i < tokens.size(); i++) {
            Token t = tokens.get(i);
            Scope cur = scopes.peek();
            if (t.isPunct('(')) {
                // CTE : nom AS ( … )
                if (i >= 2 && tokens.get(i - 1).isWord("as") && isName(tokens.get(i - 2))) names.add(name(tokens.get(i - 2)));
                cur.expectTable = false;
                scopes.push(new Scope());
                continue;
            }
            if (t.isPunct(')')) {
                if (scopes.size() > 1) scopes.pop();
                // sous-requête dans un FROM : ") alias"
                Scope outer = scopes.peek();
                if (outer.inFrom && i + 1 < tokens.size()) {
                    int j = i + 1;
                    if (tokens.get(j).isWord("as")) j++;
                    if (j < tokens.size() && isName(tokens.get(j)) && !isAliasStop(tokens.get(j))) names.add(name(tokens.get(j)));
                }
                continue;
            }
            if (t.type() == Type.WORD) {
                String w = t.lower();
                if (w.equals("from")) {
                    cur.inFrom = true;
                    cur.expectTable = true;
                    continue;
                }
                if (w.equals("join")) {
                    cur.expectTable = true;
                    continue;
                }
                if (cur.inFrom && FROM_END.contains(w)) {
                    cur.inFrom = false;
                    cur.expectTable = false;
                    continue;
                }
                if (cur.inFrom && (w.equals("on") || w.equals("using"))) {
                    cur.expectTable = false;
                    continue;
                }
            }
            if (t.isPunct(',') && cur.inFrom) {
                cur.expectTable = true;
                continue;
            }
            if (cur.expectTable && isName(t)) {
                int j = i;
                while (j < tokens.size() && (tokens.get(j).isWord("only") || tokens.get(j).isWord("lateral"))) j++;
                if (j >= tokens.size() || !isName(tokens.get(j))) continue;
                List<String> chain = new ArrayList<>();
                int start = j;
                chain.add(name(tokens.get(j)));
                while (j + 2 < tokens.size() && tokens.get(j + 1).isPunct('.') && isName(tokens.get(j + 2))) {
                    chain.add(name(tokens.get(j + 2)));
                    j += 2;
                }
                for (int k = i; k <= j; k++) tableRefTokens.add(k);
                boolean isFunction = j + 1 < tokens.size() && tokens.get(j + 1).isPunct('(');
                if (chain.size() >= 2) {
                    String schema = chain.get(chain.size() - 2);
                    if (!allowedSchemas.contains(schema)) throw schemaDenied(schema);
                }
                if (!isFunction) {
                    names.add(chain.get(chain.size() - 1));
                    tables.add(String.join(".", chain));
                    int a = j + 1;
                    if (a < tokens.size() && tokens.get(a).isWord("as")) a++;
                    if (a < tokens.size() && isName(tokens.get(a)) && !isAliasStop(tokens.get(a))) names.add(name(tokens.get(a)));
                }
                cur.expectTable = false;
                i = Math.max(i, start) + (j - start);
            }
        }

        // Passe 2 : références qualifiées hors FROM (colonnes, fonctions schéma.fonction(), virgules d'un FROM…)
        for (int i = 0; i + 2 < tokens.size(); i++) {
            if (tableRefTokens.contains(i)) continue;
            Token a = tokens.get(i);
            if (!isName(a) || !tokens.get(i + 1).isPunct('.')) continue;
            if (i > 0 && tokens.get(i - 1).isPunct('.')) continue; // milieu d'une chaîne déjà examinée
            Token b = tokens.get(i + 2);
            if (!(isName(b) || b.isPunct('*'))) continue;
            String first = name(a);
            if (!names.contains(first) && !allowedSchemas.contains(first)) {
                throw new GuardException("schema-ou-alias", "Référence « " + first + ". » inconnue : ce n'est ni un alias déclaré, "
                        + "ni un schéma autorisé (" + String.join(", ", new java.util.TreeSet<>(allowedSchemas)) + ").");
            }
        }
    }

    private GuardException schemaDenied(String schema) {
        return new GuardException("schema-interdit", "Le schéma « " + schema + " » n'est pas autorisé. Schémas lisibles : "
                + String.join(", ", new java.util.TreeSet<>(allowedSchemas)) + ".");
    }

    private static boolean isName(Token t) {
        return t.type() == Type.WORD || t.type() == Type.QUOTED;
    }

    private static boolean isAliasStop(Token t) {
        return t.type() == Type.WORD && ALIAS_STOP.contains(t.lower());
    }

    private static String name(Token t) {
        return t.lower();
    }
}
