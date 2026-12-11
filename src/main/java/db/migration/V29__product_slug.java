package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import ma.atlaswings.backoffice.product.Slugs;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Product website slug (owner, 2026-12-11): products.slug, unique. Existing products get one made
 * from their name (accents removed, -2, -3... on clashes, oldest first). Java, not SQL, so the
 * names are cleaned exactly like the app does (Slugs).
 */
public class V29__product_slug extends BaseJavaMigration {

	@Override
	public void migrate(Context context) throws Exception {
		Connection connection = context.getConnection();
		try (Statement statement = connection.createStatement()) {
			statement.execute("ALTER TABLE products ADD COLUMN slug VARCHAR(80)");
		}
		Map<UUID, String> names = new LinkedHashMap<>();
		try (Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("SELECT id, name FROM products ORDER BY created_at, id")) {
			while (rows.next()) {
				names.put(rows.getObject("id", UUID.class), rows.getString("name"));
			}
		}
		Set<String> used = new HashSet<>();
		try (PreparedStatement update = connection.prepareStatement("UPDATE products SET slug = ? WHERE id = ?")) {
			for (Map.Entry<UUID, String> product : names.entrySet()) {
				String slug = Slugs.fromName(product.getValue(), used::contains);
				used.add(slug);
				update.setString(1, slug);
				update.setObject(2, product.getKey());
				update.executeUpdate();
			}
		}
		try (Statement statement = connection.createStatement()) {
			statement.execute("ALTER TABLE products ALTER COLUMN slug SET NOT NULL");
			statement.execute("CREATE UNIQUE INDEX products_slug_uk ON products (slug)");
			statement.execute("ALTER TABLE products ADD CONSTRAINT products_slug_ck CHECK (slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$' "
					+ "AND length(slug) BETWEEN 3 AND 80)");
		}
	}

}
