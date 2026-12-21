package dev.sqlpilot.db;

import java.util.List;

public record TableInfo(String schema, String name, String type, String remarks, List<ColumnInfo> columns,
                        List<ForeignKey> foreignKeys) {
    public String qualifiedName() {
        return schema + "." + name;
    }
}
