package dev.sqlpilot.guard;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Découpe une requête SQL en jetons (mots, identifiants entre guillemets, chaînes, nombres, ponctuation).
 * Il est volontairement strict : commentaires, chaînes dollar-quoted, chaînes E'…' et caractères de contrôle
 * sont refusés, car ce sont les outils classiques pour cacher une instruction à un filtre.
 */
final class SqlTokenizer {

    enum Type { WORD, QUOTED, STRING, NUMBER, PUNCT }

    record Token(Type type, String text, int pos) {
        /** Texte en minuscules ; pour un identifiant entre guillemets, le contenu sans guillemets. */
        String lower() {
            return text.toLowerCase(Locale.ROOT);
        }

        boolean isWord(String w) {
            return type == Type.WORD && text.equalsIgnoreCase(w);
        }

        boolean isPunct(char c) {
            return type == Type.PUNCT && text.length() == 1 && text.charAt(0) == c;
        }
    }

    private SqlTokenizer() {}

    static List<Token> tokenize(String sql) throws GuardException {
        List<Token> out = new ArrayList<>();
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c < 0x20 || c == 0x7f) {
                throw new GuardException("caractere-controle", "Caractère de contrôle interdit à la position " + i + ".");
            } else if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                throw new GuardException("commentaire", "Les commentaires SQL (--) sont interdits : retire-les de la requête.");
            } else if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                throw new GuardException("commentaire", "Les commentaires SQL (/* */) sont interdits : retire-les de la requête.");
            } else if (c == '\'') {
                int end = closing(sql, i, '\'');
                Token prev = out.isEmpty() ? null : out.get(out.size() - 1);
                if (prev != null && prev.type() == Type.WORD && prev.pos() + prev.text().length() == i
                        && (prev.text().equalsIgnoreCase("e") || prev.text().equalsIgnoreCase("u"))) {
                    throw new GuardException("chaine-echappee", "Les chaînes E'...' / U&'...' sont interdites : utilise une chaîne simple '...'.");
                }
                out.add(new Token(Type.STRING, sql.substring(i, end + 1), i));
                i = end + 1;
            } else if (c == '"') {
                int end = closing(sql, i, '"');
                out.add(new Token(Type.QUOTED, sql.substring(i + 1, end).replace("\"\"", "\""), i));
                i = end + 1;
            } else if (c == '$') {
                throw new GuardException("dollar", "Le caractère « $ » (paramètres, chaînes dollar-quoted) est interdit.");
            } else if (c == '\\') {
                throw new GuardException("antislash", "Le caractère « \\ » est interdit en dehors d'une chaîne.");
            } else if (Character.isDigit(c)) {
                int j = i + 1;
                while (j < n && (Character.isDigit(sql.charAt(j)) || sql.charAt(j) == '.')) j++;
                if (j < n && (sql.charAt(j) == 'e' || sql.charAt(j) == 'E')) {
                    int k = j + 1;
                    if (k < n && (sql.charAt(k) == '+' || sql.charAt(k) == '-')) k++;
                    if (k < n && Character.isDigit(sql.charAt(k))) {
                        while (k < n && Character.isDigit(sql.charAt(k))) k++;
                        j = k;
                    }
                }
                out.add(new Token(Type.NUMBER, sql.substring(i, j), i));
                i = j;
            } else if (Character.isLetter(c) || c == '_') {
                int j = i + 1;
                while (j < n && (Character.isLetterOrDigit(sql.charAt(j)) || sql.charAt(j) == '_')) j++;
                out.add(new Token(Type.WORD, sql.substring(i, j), i));
                i = j;
            } else {
                out.add(new Token(Type.PUNCT, String.valueOf(c), i));
                i++;
            }
        }
        return out;
    }

    /** Position du guillemet fermant (le guillemet doublé est un échappement). */
    private static int closing(String s, int open, char quote) throws GuardException {
        int i = open + 1;
        while (i < s.length()) {
            if (s.charAt(i) == quote) {
                if (i + 1 < s.length() && s.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i;
            }
            i++;
        }
        throw new GuardException("non-termine", "Chaîne ou identifiant non terminé (guillemet manquant).");
    }
}
