-- Product accessibility and fitness (design/product-accessibility). null = not answered; existing products
-- start with every question unanswered and no "not suitable for" box checked.
ALTER TABLE products ADD COLUMN accessibility JSONB NOT NULL DEFAULT
    '{"wheelchair": null, "allSurfacesAccessible": null, "stroller": null, "serviceAnimals": null,
      "notSuitableFor": {"babiesUnderAge": null, "backProblems": false, "pregnant": false, "heartProblems": false},
      "difficulty": null}';
