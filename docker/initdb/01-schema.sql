-- Schéma « métier » (privé) : contient des données personnelles, jamais exposé au serveur MCP.
CREATE SCHEMA IF NOT EXISTS shop;

CREATE TABLE shop.customers (
    id         integer PRIMARY KEY,
    first_name text NOT NULL,
    last_name  text NOT NULL,
    email      text NOT NULL,
    phone      text,
    city       text NOT NULL,
    segment    text NOT NULL CHECK (segment IN ('particulier', 'pro')),
    created_on date NOT NULL
);

CREATE TABLE shop.products (
    id       integer PRIMARY KEY,
    name     text NOT NULL,
    category text NOT NULL,
    price    numeric(10,2) NOT NULL
);

CREATE TABLE shop.orders (
    id          integer PRIMARY KEY,
    customer_id integer NOT NULL REFERENCES shop.customers (id),
    status      text NOT NULL CHECK (status IN ('payée', 'expédiée', 'annulée')),
    ordered_on  date NOT NULL
);

CREATE TABLE shop.order_items (
    order_id   integer NOT NULL REFERENCES shop.orders (id),
    product_id integer NOT NULL REFERENCES shop.products (id),
    quantity   integer NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (order_id, product_id)
);
