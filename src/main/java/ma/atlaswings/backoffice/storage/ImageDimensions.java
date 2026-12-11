package ma.atlaswings.backoffice.storage;

/**
 * The width and height of a JPG, PNG or WebP, read from the file header only (no decoding, so a
 * huge or broken image costs nothing). Null when the header can't be read.
 */
public final class ImageDimensions {

	private ImageDimensions() {
	}

	/** @param contentType image/jpeg, image/png or image/webp */
	public static Size of(byte[] bytes, String contentType) {
		try {
			return switch (contentType) {
				case "image/png" -> png(bytes);
				case "image/jpeg" -> jpeg(bytes);
				case "image/webp" -> webp(bytes);
				default -> null;
			};
		}
		catch (RuntimeException ex) {
			return null;
		}
	}

	/** IHDR: width and height, big-endian, at bytes 16 and 20. */
	private static Size png(byte[] b) {
		if (b.length < 24) {
			return null;
		}
		return valid(be32(b, 16), be32(b, 20));
	}

	/** The first SOF marker (C0-CF but C4, C8, CC) has height then width. */
	private static Size jpeg(byte[] b) {
		int i = 2;
		while (i + 9 < b.length) {
			if ((b[i] & 0xFF) != 0xFF) {
				i++;
				continue;
			}
			int marker = b[i + 1] & 0xFF;
			if (marker == 0xFF) {
				i++;
				continue;
			}
			if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
				i += 2;
				continue;
			}
			int length = be16(b, i + 2);
			boolean sof = marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
			if (sof) {
				return valid(be16(b, i + 7), be16(b, i + 5));
			}
			if (length < 2) {
				return null;
			}
			i += 2 + length;
		}
		return null;
	}

	/** RIFF....WEBP then a VP8 (lossy), VP8L (lossless) or VP8X (extended) chunk. */
	private static Size webp(byte[] b) {
		if (b.length < 30) {
			return null;
		}
		String chunk = new String(b, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
		return switch (chunk) {
			case "VP8 " -> valid(le16(b, 26) & 0x3FFF, le16(b, 28) & 0x3FFF);
			case "VP8L" -> {
				int bits = le32(b, 21);
				yield valid((bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1);
			}
			case "VP8X" -> valid(le24(b, 24) + 1, le24(b, 27) + 1);
			default -> null;
		};
	}

	private static Size valid(int width, int height) {
		return (width > 0 && height > 0 && width <= 100_000 && height <= 100_000) ? new Size(width, height) : null;
	}

	private static int be16(byte[] b, int i) {
		return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
	}

	private static int be32(byte[] b, int i) {
		return ((b[i] & 0xFF) << 24) | ((b[i + 1] & 0xFF) << 16) | ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
	}

	private static int le16(byte[] b, int i) {
		return (b[i] & 0xFF) | ((b[i + 1] & 0xFF) << 8);
	}

	private static int le24(byte[] b, int i) {
		return (b[i] & 0xFF) | ((b[i + 1] & 0xFF) << 8) | ((b[i + 2] & 0xFF) << 16);
	}

	private static int le32(byte[] b, int i) {
		return le24(b, i) | ((b[i + 3] & 0xFF) << 24);
	}

	public record Size(int width, int height) {
	}

}
