package dev.sqlpilot.db;

public record ForeignKey(String column, String refTable, String refColumn) {
}
