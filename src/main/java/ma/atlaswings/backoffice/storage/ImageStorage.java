package ma.atlaswings.backoffice.storage;

import java.util.Optional;

/**
 * Where uploaded images live (product images). Today: a local folder ({@link LocalImageStorage}).
 * Later: Cloudflare R2, behind this same interface. Keys are made by the app only, like
 * {@code products/<productId>/<imageId>.jpg}; never from user input.
 */
public interface ImageStorage {

	void save(String key, byte[] bytes);

	/** Empty when there is no file for this key. */
	Optional<byte[]> read(String key);

	/** No error when the file is already gone. */
	void delete(String key);

}
