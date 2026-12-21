package dev.sqlpilot.db;

/** Erreur d'exécution (délai dépassé, erreur SQL, serveur occupé) avec un message exploitable par le modèle. */
public class QueryException extends Exception {
    private static final long serialVersionUID = 1L;

    public QueryException(String message, Throwable cause) {
        super(message, cause);
    }

    public QueryException(String message) {
        super(message);
    }
}
