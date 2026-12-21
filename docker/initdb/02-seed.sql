-- Données de démonstration 100 % déterministes (aucun random()) : mêmes résultats à chaque démarrage.
INSERT INTO shop.customers
SELECT g,
       (ARRAY['Amine','Sarra','Yassine','Mariem','Omar','Ines','Walid','Nour'])[1 + g % 8],
       (ARRAY['Ben Salah','Trabelsi','Gharbi','Jebali','Mansour','Haddad'])[1 + g % 6],
       'client' || g || '@example.org',
       '+2169' || lpad((1000000 + g * 37)::text, 7, '0'),
       (ARRAY['Tunis','Sfax','Sousse','Bizerte','Nabeul','Gabès'])[1 + g % 6],
       CASE WHEN g % 4 = 0 THEN 'pro' ELSE 'particulier' END,
       DATE '2025-01-01' + (g * 3 % 360)
FROM generate_series(1, 200) g;

INSERT INTO shop.products
SELECT g,
       'Produit ' || g,
       (ARRAY['Informatique','Maison','Sport','Lecture','Jardin'])[1 + g % 5],
       (10 + (g * 7) % 190)::numeric(10,2)
FROM generate_series(1, 40) g;

INSERT INTO shop.orders
SELECT g,
       1 + (g * 7) % 200,
       (ARRAY['payée','expédiée','payée','annulée'])[1 + g % 4],
       DATE '2026-01-01' + (g % 330)
FROM generate_series(1, 1500) g;

INSERT INTO shop.order_items
SELECT o, 1 + (o * 3 + k * 11) % 40, 1 + (o + k) % 5
FROM generate_series(1, 1500) o, generate_series(0, 2) k
ON CONFLICT DO NOTHING;
