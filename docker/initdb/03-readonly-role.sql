-- Le vrai rempart : un rôle qui NE PEUT PHYSIQUEMENT PAS écrire ni lire hors des vues publiées.
-- Le garde SQL de l'application n'est qu'une défense en profondeur par-dessus.
CREATE SCHEMA analytics;

-- Vues sans données personnelles (pas d'email, de téléphone ni de nom).
CREATE VIEW analytics.customers AS
    SELECT id, city, segment, created_on FROM shop.customers;

CREATE VIEW analytics.products AS
    SELECT id, name, category, price FROM shop.products;

CREATE VIEW analytics.orders AS
    SELECT id, customer_id, status, ordered_on FROM shop.orders;

CREATE VIEW analytics.order_items AS
    SELECT order_id, product_id, quantity FROM shop.order_items;

COMMENT ON VIEW analytics.customers   IS 'Clients (sans données personnelles)';
COMMENT ON VIEW analytics.orders      IS 'Commandes : statut payée / expédiée / annulée';
COMMENT ON VIEW analytics.order_items IS 'Lignes de commande (quantité par produit)';
COMMENT ON VIEW analytics.products    IS 'Catalogue produits';

CREATE ROLE mcp_reader LOGIN PASSWORD 'mcp_reader_pw' NOSUPERUSER NOCREATEDB NOCREATEROLE;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
REVOKE ALL ON SCHEMA shop FROM mcp_reader;
GRANT CONNECT ON DATABASE shop TO mcp_reader;
GRANT USAGE ON SCHEMA analytics TO mcp_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA analytics TO mcp_reader;

-- Sessions en lecture seule et bornées dans le temps, quoi que fasse le client.
ALTER ROLE mcp_reader SET default_transaction_read_only = on;
ALTER ROLE mcp_reader SET statement_timeout = '10s';
ALTER ROLE mcp_reader SET idle_in_transaction_session_timeout = '15s';
ALTER ROLE mcp_reader CONNECTION LIMIT 10;
