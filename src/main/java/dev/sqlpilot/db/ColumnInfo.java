package dev.sqlpilot.db;

public record ColumnInfo(String name, String type, boolean nullable, boolean primaryKey, boolean masked) {
}
