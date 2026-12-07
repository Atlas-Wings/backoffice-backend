package ma.atlaswings.backoffice.storage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Images in a local folder ({@code app.storage.local-dir}, default {@code data/uploads}). In
 * Docker this folder must be a volume, or the images are lost when the container is rebuilt.
 * A file is written to a temporary name first, then moved, so a half-written image is never
 * served.
 */
@Component
public class LocalImageStorage implements ImageStorage {

	/** Folders and file names made of letters, digits, "-", "_" and one "." for the extension. */
	private static final Pattern SAFE_KEY = Pattern.compile("[A-Za-z0-9_-]+(/[A-Za-z0-9_-]+)*(\\.[a-z0-9]{1,5})?");

	private final Path root;

	public LocalImageStorage(@Value("${app.storage.local-dir:data/uploads}") String dir) {
		this.root = Path.of(dir).toAbsolutePath().normalize();
	}

	@Override
	public void save(String key, byte[] bytes) {
		Path target = path(key);
		try {
			Files.createDirectories(target.getParent());
			Path temp = Files.createTempFile(target.getParent(), ".upload-", ".tmp");
			try {
				Files.write(temp, bytes);
				Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			}
			finally {
				Files.deleteIfExists(temp);
			}
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Could not save the image", ex);
		}
	}

	@Override
	public Optional<byte[]> read(String key) {
		try {
			return Optional.of(Files.readAllBytes(path(key)));
		}
		catch (NoSuchFileException ex) {
			return Optional.empty();
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Could not read the image", ex);
		}
	}

	@Override
	public void delete(String key) {
		try {
			Files.deleteIfExists(path(key));
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Could not delete the image", ex);
		}
	}

	/** The file of a key, always inside the root folder. */
	private Path path(String key) {
		if (key == null || !SAFE_KEY.matcher(key).matches()) {
			throw new IllegalArgumentException("Bad storage key");
		}
		Path path = this.root.resolve(key).normalize();
		if (!path.startsWith(this.root)) {
			throw new IllegalArgumentException("Bad storage key");
		}
		return path;
	}

}
