# SqlPilot MCP

Serveur **MCP (Model Context Protocol)** en **Java 21** qui permet à un agent IA (Claude Desktop ou tout client MCP)
d'interroger une base **PostgreSQL en langage naturel**, en **lecture seule** et de façon **sécurisée**.

L'agent découvre le schéma, écrit lui-même le SQL, et le serveur décide si la requête a le droit de s'exécuter.

```
 Agent / client MCP ──JSON-RPC──▶ SqlPilot ──JDBC (rôle lecture seule)──▶ PostgreSQL
   (stdio ou HTTP)                 │
                                   ├─ SqlGuard      : analyse lexicale de la requête, refus avant la base
                                   ├─ SchemaCatalog : tables / colonnes / clés étrangères (DatabaseMetaData)
                                   ├─ QueryExecutor : timeout, plafond de lignes, masquage, concurrence bornée
                                   └─ AuditLog      : une ligne JSON par appel (accepté ou refusé)
```

## Modèle de sécurité (en couches)

| Couche | Rôle |
|---|---|
| **Rôle PostgreSQL `mcp_reader`** | **Le vrai rempart.** `SELECT` sur des vues du schéma `analytics` uniquement, `default_transaction_read_only=on`, `statement_timeout`. Même un SQL qui passerait tous les contrôles ne peut rien écrire ni lire hors des vues. |
| **Vues `analytics.*`** | Publient les données sans les données personnelles (pas d'email ni de téléphone). |
| **`SqlGuard`** | Défense en profondeur : une seule instruction `SELECT`/`WITH`, pas de commentaires, pas de `$`, mots-clés d'écriture et fonctions dangereuses refusés (`pg_sleep`, `lo_*`, `dblink`, `set_config`…), liste blanche de schémas. Les refus sont renvoyés à l'agent avec la règle et un conseil, pour qu'il corrige sa requête. |
| **`QueryExecutor`** | Connexion en lecture seule + rollback, `setQueryTimeout`, plafond de lignes avec indicateur `truncated`, au plus N requêtes simultanées, colonnes sensibles masquées (`***`). |
| **Transport HTTP** | Jeton `Bearer` (comparaison en temps constant), contrôle de l'en-tête `Origin`, corps limité à 1 Mo, écoute sur `127.0.0.1` par défaut. |
| **Audit** | JSON Lines : date, outil, requête, règle de refus, durée. |

> Le garde SQL est volontairement strict (il refuse parfois une requête valide) : il ne remplace pas les droits de la base, il les complète.

## Outils MCP exposés

| Outil | Description |
|---|---|
| `list_tables` | Tables et vues lisibles |
| `describe_table` | Colonnes, types, clés primaires et étrangères, colonnes masquées |
| `sample_rows` | Aperçu de 20 lignes au maximum |
| `run_select` | Exécute un `SELECT` validé (`sql`, `max_rows` optionnel) |

Ressource : `sqlpilot://schema` (schéma complet en Markdown).

## Démarrage rapide (Docker)

```bash
export MCP_TOKEN=un-secret-long
docker compose up --build
```

PostgreSQL 16 démarre avec un jeu de données de démonstration déterministe (200 clients, 1 500 commandes), puis SqlPilot écoute sur `http://127.0.0.1:8090/mcp`.

```bash
curl -s http://127.0.0.1:8090/mcp \
  -H "Authorization: Bearer $MCP_TOKEN" \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"run_select","arguments":{"sql":"SELECT city, COUNT(*) AS n FROM analytics.customers GROUP BY city ORDER BY n DESC"}}}'
```

Une tentative d'écriture est refusée :

```bash
curl -s http://127.0.0.1:8090/mcp -H "Authorization: Bearer $MCP_TOKEN" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"run_select","arguments":{"sql":"DELETE FROM analytics.orders"}}}'
# -> Requête refusée (lecture-seule) : ...
```

## Utilisation avec Claude Desktop (stdio)

```bash
mvn package            # produit target/sqlpilot.jar
```

```json
{
  "mcpServers": {
    "sqlpilot": {
      "command": "java",
      "args": ["-jar", "/chemin/vers/target/sqlpilot.jar", "stdio"],
      "env": {
        "DB_URL": "jdbc:postgresql://localhost:5432/shop",
        "DB_USER": "mcp_reader",
        "DB_PASSWORD": "mcp_reader_pw",
        "ALLOWED_SCHEMAS": "analytics"
      }
    }
  }
}
```

Puis demander par exemple : *« Quelles sont les 3 villes avec le plus de commandes payées ? »*

## Configuration (variables d'environnement)

| Variable | Défaut | Rôle |
|---|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | – | Connexion JDBC (utiliser un rôle lecture seule) |
| `ALLOWED_SCHEMAS` | `analytics` | Schémas lisibles (liste séparée par des virgules) |
| `MAX_ROWS` | `200` | Lignes max par requête (plafond absolu 1000) |
| `QUERY_TIMEOUT_SECONDS` | `10` | Délai maximum par requête |
| `MAX_CONCURRENT_QUERIES` | `4` | Requêtes simultanées |
| `MASKED_COLUMNS` | `email,phone,telephone,iban,password,password_hash` | Colonnes masquées |
| `HTTP_HOST` / `HTTP_PORT` | `127.0.0.1` / `8090` | Écoute HTTP |
| `MCP_TOKEN` | vide | Jeton Bearer (obligatoire hors localhost) |
| `ALLOWED_ORIGINS` | vide | Origines autorisées (navigateur) |
| `AUDIT_FILE` | vide | Fichier d'audit JSON Lines en plus de stderr |

## Tests

```bash
mvn test
```

40 tests : garde SQL (cas d'attaque et requêtes légitimes), catalogue et exécuteur sur une vraie base JDBC
(Apache Derby embarquée : timeout, troncature, masquage, erreurs), protocole MCP (`initialize`, `tools/*`, `resources/*`,
batch, notifications, audit), transport stdio et transport HTTP (jeton, `Origin`, 202, 405, 413).

## Ce qui a été vérifié, et ce qui ne l'a pas été

Dit franchement, pour pouvoir défendre le projet en entretien :

- **Vérifié** : compilation Java 21 sans avertissement (`-Xlint:all`) ; les 40 tests passent ; serveur lancé en stdio et en HTTP
  (curl : 401 sans jeton, 403 mauvaise origine, 413 corps trop gros, refus d'écriture et de schéma interdit, masquage, audit).
- **Non vérifié dans l'environnement de développement** (pas d'accès à Maven Central ni à Docker) : le build Maven complet
  (`mvn package`), l'image Docker, et l'exécution contre un vrai PostgreSQL. Les tests JDBC utilisent Derby, et les scripts
  `docker/initdb` n'ont pas été exécutés sur PostgreSQL. À valider avec `docker compose up --build` avant de publier.
- Le garde SQL est lexical, pas un parseur SQL complet : c'est pourquoi les droits du rôle PostgreSQL sont la protection réelle.

## Pistes d'amélioration

Pool de connexions (HikariCP), authentification OAuth pour le transport HTTP, limitation de débit par client, métriques,
parseur SQL complet (JSqlParser) en complément du garde lexical.
