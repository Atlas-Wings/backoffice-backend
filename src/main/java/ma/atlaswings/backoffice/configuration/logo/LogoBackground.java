package ma.atlaswings.backoffice.configuration.logo;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import ma.atlaswings.backoffice.configuration.LogoFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Removes a plain background from a FETCHED logo (owner decision; uploaded logos are never
 * touched). Raster logos (PNG, JPEG, ICO): only when the image's border is clearly one
 * opaque colour. The background is flood-filled from the border, so a colour enclosed
 * inside the logo (the white inside an "O") is kept. Pixels close to the background colour
 * become transparent with a soft edge ("colour to alpha", so anti-aliased edges stay clean
 * and lose the old background's tint), then empty transparent margins are trimmed. The
 * result is a PNG with alpha. SVG: only a full-size background {@code <rect>} right after
 * the {@code <svg>} tag is removed. WebP (no decoder in the JDK) and anything that cannot
 * be read safely are kept as they are. This never fails: on any doubt the logo is unchanged.
 */
public final class LogoBackground {

	private static final Logger logger = LoggerFactory.getLogger(LogoBackground.class);

	/** Larger images are kept as they are (memory). */
	static final int MAX_PIXELS = 2_000_000;

	/** The four corners must be this close to each other (0..255 per channel). */
	private static final int CORNER_TOLERANCE = 12;

	/** A border pixel is "background" when it is this close to the corner colour. */
	private static final int BORDER_TOLERANCE = 24;

	/** At least this share of the border must be background, and opaque. */
	private static final double BORDER_SHARE = 0.95;

	/** Pixels this close become fully transparent. */
	private static final int CLEAR = 16;

	/** The flood fill goes through pixels this close; between CLEAR and FILL the edge is soft. */
	private static final int FILL = 48;

	/** In the removed background, a pixel this transparent (of 255) becomes fully transparent. */
	private static final int HALO = 32;

	private static final Pattern SVG_BACKGROUND = Pattern.compile(
			"(<svg\\b[^>]*>\\s*(?:<title>[^<]*</title>\\s*)?(?:<desc>[^<]*</desc>\\s*)?)(<rect\\b([^>]*?)(?:/>|>\\s*</rect>))",
			Pattern.CASE_INSENSITIVE);

	private static final Pattern VIEW_BOX = Pattern.compile("viewBox\\s*=\\s*[\"']\\s*([-\\d.eE]+)[\\s,]+([-\\d.eE]+)[\\s,]+([-\\d.eE]+)[\\s,]+([-\\d.eE]+)\\s*[\"']",
			Pattern.CASE_INSENSITIVE);

	private LogoBackground() {
	}

	/** The logo after cleaning; the same bytes and type when nothing was changed. */
	public record Result(String contentType, byte[] bytes, boolean changed) {
	}

	public static Result clean(String contentType, byte[] bytes) {
		try {
			Result result = switch (contentType) {
				case "image/png", "image/jpeg" -> raster(decode(bytes));
				case "image/x-icon" -> raster(decodeIco(bytes));
				case "image/svg+xml" -> svg(bytes);
				default -> null;
			};
			return (result != null) ? result : new Result(contentType, bytes, false);
		}
		catch (Exception | OutOfMemoryError ex) {
			logger.info("Brand logo: background kept ({})", ex.getClass().getSimpleName());
			return new Result(contentType, bytes, false);
		}
	}

	// ---- raster ----

	private static Result raster(BufferedImage image) throws IOException {
		if (image == null || image.getWidth() < 3 || image.getHeight() < 3) {
			return null;
		}
		int width = image.getWidth();
		int height = image.getHeight();
		int[] argb = image.getRGB(0, 0, width, height, null, 0, width);
		Integer border = borderColour(argb, width, height);
		if (border == null) {
			return null;
		}
		int background = border;
		boolean[] filled = fill(argb, width, height, background);
		int count = 0;
		for (boolean f : filled) {
			count += f ? 1 : 0;
		}
		int total = width * height;
		// Nothing worth removing, or the whole image is "background" (a white logo on white).
		if (count < total * 0.005 || count > total * 0.97) {
			return null;
		}
		int[] out = argb.clone();
		for (int i = 0; i < total; i++) {
			if (filled[i]) {
				int soft = (distance(argb[i], background) <= CLEAR) ? 0 : colourToAlpha(argb[i], background);
				// A nearly invisible pixel (JPEG noise around the logo) is dropped, not kept as a halo.
				out[i] = (alpha(soft) < HALO) ? 0 : soft;
			}
		}
		// The one-pixel ring of the logo that touches the removed background. An anti-aliased
		// pixel is a mix of the logo colour next to it and the background: it keeps that logo
		// colour with the matching transparency. A solid logo pixel stays as it is.
		boolean[] ring = new boolean[total];
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				ring[y * width + x] = !filled[y * width + x] && touchesFill(filled, width, height, x, y);
			}
		}
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				if (ring[y * width + x]) {
					out[y * width + x] = softEdge(argb, filled, ring, width, height, x, y, background);
				}
			}
		}
		BufferedImage trimmed = trim(out, width, height);
		if (trimmed == null) {
			return null;
		}
		ByteArrayOutputStream png = new ByteArrayOutputStream();
		if (!ImageIO.write(trimmed, "png", png) || png.size() > LogoFiles.MAX_BYTES) {
			return null;
		}
		return new Result("image/png", png.toByteArray(), true);
	}

	/** @return the border's single opaque colour (alpha 255), or null when it is not one colour */
	private static Integer borderColour(int[] argb, int width, int height) {
		int[] corners = { argb[0], argb[width - 1], argb[(height - 1) * width], argb[height * width - 1] };
		int r = 0;
		int g = 0;
		int b = 0;
		for (int corner : corners) {
			if (alpha(corner) < 250) {
				return null;
			}
			r += red(corner);
			g += green(corner);
			b += blue(corner);
		}
		int reference = 0xFF000000 | ((r / 4) << 16) | ((g / 4) << 8) | (b / 4);
		for (int corner : corners) {
			if (distance(corner, reference) > CORNER_TOLERANCE) {
				return null;
			}
		}
		int border = 0;
		int matching = 0;
		for (int x = 0; x < width; x++) {
			matching += matches(argb[x], reference) + matches(argb[(height - 1) * width + x], reference);
			border += 2;
		}
		for (int y = 1; y < height - 1; y++) {
			matching += matches(argb[y * width], reference) + matches(argb[y * width + width - 1], reference);
			border += 2;
		}
		return (matching >= border * BORDER_SHARE) ? Integer.valueOf(reference) : null;
	}

	private static int matches(int pixel, int reference) {
		return (alpha(pixel) >= 250 && distance(pixel, reference) <= BORDER_TOLERANCE) ? 1 : 0;
	}

	/** Flood fill from every border pixel, through pixels close to the background only. */
	private static boolean[] fill(int[] argb, int width, int height, int background) {
		boolean[] filled = new boolean[argb.length];
		int[] stack = new int[argb.length];
		int top = 0;
		for (int x = 0; x < width; x++) {
			top = push(argb, filled, stack, top, x, background);
			top = push(argb, filled, stack, top, (height - 1) * width + x, background);
		}
		for (int y = 1; y < height - 1; y++) {
			top = push(argb, filled, stack, top, y * width, background);
			top = push(argb, filled, stack, top, y * width + width - 1, background);
		}
		while (top > 0) {
			int i = stack[--top];
			int x = i % width;
			int y = i / width;
			if (x > 0) {
				top = push(argb, filled, stack, top, i - 1, background);
			}
			if (x < width - 1) {
				top = push(argb, filled, stack, top, i + 1, background);
			}
			if (y > 0) {
				top = push(argb, filled, stack, top, i - width, background);
			}
			if (y < height - 1) {
				top = push(argb, filled, stack, top, i + width, background);
			}
		}
		return filled;
	}

	private static int push(int[] argb, boolean[] filled, int[] stack, int top, int i, int background) {
		if (filled[i] || alpha(argb[i]) < 250 || distance(argb[i], background) > FILL) {
			return top;
		}
		filled[i] = true;
		stack[top] = i;
		return top + 1;
	}

	private static boolean touchesFill(boolean[] filled, int width, int height, int x, int y) {
		int i = y * width + x;
		return (x > 0 && filled[i - 1]) || (x < width - 1 && filled[i + 1]) || (y > 0 && filled[i - width])
				|| (y < height - 1 && filled[i + width]);
	}

	/**
	 * An edge pixel as "inner logo colour at some coverage": the coverage is how far the pixel
	 * goes from the background towards its neighbour inside the logo.
	 */
	private static int softEdge(int[] argb, boolean[] filled, boolean[] ring, int width, int height, int x, int y,
			int background) {
		int pixel = argb[y * width + x];
		int inner = 0;
		int far = -1;
		for (int dy = -1; dy <= 1; dy++) {
			for (int dx = -1; dx <= 1; dx++) {
				int nx = x + dx;
				int ny = y + dy;
				if (nx < 0 || ny < 0 || nx >= width || ny >= height) {
					continue;
				}
				int n = ny * width + nx;
				if (!filled[n] && !ring[n] && alpha(argb[n]) >= 250 && distance(argb[n], background) > far) {
					far = distance(argb[n], background);
					inner = argb[n];
				}
			}
		}
		if (far < 0 || alpha(pixel) < 250) {
			return pixel;
		}
		double[] towards = { red(inner) - red(background), green(inner) - green(background), blue(inner) - blue(background) };
		double[] seen = { red(pixel) - red(background), green(pixel) - green(background), blue(pixel) - blue(background) };
		double length = towards[0] * towards[0] + towards[1] * towards[1] + towards[2] * towards[2];
		if (length == 0) {
			return pixel;
		}
		double coverage = (seen[0] * towards[0] + seen[1] * towards[1] + seen[2] * towards[2]) / length;
		if (coverage >= 0.9) {
			return pixel;
		}
		int outAlpha = clamp((int) Math.round(Math.max(coverage, 0) * 255));
		return (outAlpha == 0) ? 0 : (outAlpha << 24) | (inner & 0xFFFFFF);
	}

	/**
	 * "Colour to alpha": the most transparent pixel that, laid over the background, gives the
	 * same colour. Pure background → transparent; a colour far from it → opaque.
	 */
	static int colourToAlpha(int pixel, int background) {
		int[] c = { red(pixel), green(pixel), blue(pixel) };
		int[] bg = { red(background), green(background), blue(background) };
		double a = 0;
		for (int k = 0; k < 3; k++) {
			double part;
			if (c[k] > bg[k]) {
				part = (bg[k] == 255) ? 0 : (c[k] - bg[k]) / (255.0 - bg[k]);
			}
			else if (c[k] < bg[k]) {
				part = (bg[k] == 0) ? 0 : (bg[k] - c[k]) / (double) bg[k];
			}
			else {
				part = 0;
			}
			a = Math.max(a, part);
		}
		int outAlpha = clamp((int) Math.round(a * alpha(pixel)));
		if (outAlpha == 0) {
			return 0;
		}
		int[] fg = new int[3];
		for (int k = 0; k < 3; k++) {
			fg[k] = clamp((int) Math.round(bg[k] + (c[k] - bg[k]) / a));
		}
		return (outAlpha << 24) | (fg[0] << 16) | (fg[1] << 8) | fg[2];
	}

	/** Cuts empty transparent margins; never cuts into the logo. */
	private static BufferedImage trim(int[] argb, int width, int height) {
		int minX = width;
		int minY = height;
		int maxX = -1;
		int maxY = -1;
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				if (alpha(argb[y * width + x]) > 0) {
					minX = Math.min(minX, x);
					maxX = Math.max(maxX, x);
					minY = Math.min(minY, y);
					maxY = Math.max(maxY, y);
				}
			}
		}
		if (maxX < 0) {
			return null;
		}
		int w = maxX - minX + 1;
		int h = maxY - minY + 1;
		BufferedImage result = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
		result.setRGB(0, 0, w, h, argb, minY * width + minX, width);
		return result;
	}

	private static BufferedImage decode(byte[] bytes) throws IOException {
		try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
			Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
			if (!readers.hasNext()) {
				return null;
			}
			ImageReader reader = readers.next();
			try {
				reader.setInput(input, true, true);
				// Check the size BEFORE decoding (a small file can declare a huge image).
				if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS) {
					return null;
				}
				return reader.read(0);
			}
			finally {
				reader.dispose();
			}
		}
	}

	/** The largest image of a Windows icon: an embedded PNG, or a 32/24-bit bitmap. */
	static BufferedImage decodeIco(byte[] bytes) throws IOException {
		ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
		int count = buffer.getShort(4) & 0xffff;
		int best = -1;
		long bestScore = -1;
		for (int i = 0; i < count && 6 + i * 16 + 16 <= bytes.length; i++) {
			int entry = 6 + i * 16;
			int w = (bytes[entry] & 0xff) == 0 ? 256 : bytes[entry] & 0xff;
			int h = (bytes[entry + 1] & 0xff) == 0 ? 256 : bytes[entry + 1] & 0xff;
			int bpp = buffer.getShort(entry + 6) & 0xffff;
			long score = (long) w * h * 64 + bpp;
			if (score > bestScore) {
				bestScore = score;
				best = entry;
			}
		}
		if (best < 0) {
			return null;
		}
		int size = buffer.getInt(best + 8);
		int offset = buffer.getInt(best + 12);
		if (offset < 0 || size <= 0 || (long) offset + size > bytes.length) {
			return null;
		}
		byte[] data = java.util.Arrays.copyOfRange(bytes, offset, offset + size);
		if (data.length > 8 && data[0] == (byte) 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G') {
			return decode(data);
		}
		return decodeDib(ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN));
	}

	private static BufferedImage decodeDib(ByteBuffer dib) {
		int header = dib.getInt(0);
		int width = dib.getInt(4);
		int height = Math.abs(dib.getInt(8)) / 2;
		int bpp = dib.getShort(14) & 0xffff;
		int compression = dib.getInt(16);
		if (header < 40 || width <= 0 || height <= 0 || width > 1024 || height > 1024 || compression != 0
				|| (bpp != 32 && bpp != 24)) {
			return null;
		}
		int stride = ((width * bpp + 31) / 32) * 4;
		int maskStride = ((width + 31) / 32) * 4;
		int pixels = header;
		int mask = pixels + stride * height;
		if (mask + (long) maskStride * height > dib.limit() && bpp == 24) {
			return null;
		}
		if (pixels + (long) stride * height > dib.limit()) {
			return null;
		}
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
		boolean anyAlpha = false;
		int[] argb = new int[width * height];
		for (int row = 0; row < height; row++) {
			int y = height - 1 - row; // bottom-up
			for (int x = 0; x < width; x++) {
				int p = pixels + row * stride + x * (bpp / 8);
				int b = dib.get(p) & 0xff;
				int g = dib.get(p + 1) & 0xff;
				int r = dib.get(p + 2) & 0xff;
				int a = (bpp == 32) ? dib.get(p + 3) & 0xff : 255;
				anyAlpha |= bpp == 32 && a != 0;
				argb[y * width + x] = (a << 24) | (r << 16) | (g << 8) | b;
			}
		}
		boolean useMask = (bpp == 24 || !anyAlpha) && mask + (long) maskStride * height <= dib.limit();
		for (int row = 0; row < height; row++) {
			int y = height - 1 - row;
			for (int x = 0; x < width; x++) {
				int i = y * width + x;
				if (bpp == 32 && !anyAlpha) {
					argb[i] |= 0xFF000000;
				}
				if (useMask && ((dib.get(mask + row * maskStride + x / 8) >> (7 - x % 8)) & 1) == 1) {
					argb[i] = 0;
				}
			}
		}
		image.setRGB(0, 0, width, height, argb, 0, width);
		return image;
	}

	// ---- SVG ----

	/** Removes a full-size background rect, only when it is the first thing in the SVG. */
	private static Result svg(byte[] bytes) {
		String text = new String(bytes, StandardCharsets.UTF_8);
		Matcher m = SVG_BACKGROUND.matcher(text);
		if (!m.find()) {
			return null;
		}
		String svgTag = m.group(1);
		String attributes = m.group(3);
		if (!isZero(attribute(attributes, "x")) || !isZero(attribute(attributes, "y"))
				|| attribute(attributes, "transform") != null || attribute(attributes, "mask") != null
				|| attribute(attributes, "clip-path") != null) {
			return null;
		}
		String fill = attribute(attributes, "fill");
		String style = attribute(attributes, "style");
		if ((fill == null && (style == null || !style.toLowerCase(Locale.ROOT).contains("fill")))
				|| "none".equalsIgnoreCase(fill)) {
			return null;
		}
		if (!fullSize(attribute(attributes, "width"), attribute(attributes, "height"), svgTag)) {
			return null;
		}
		String cleaned = text.substring(0, m.start(2)) + text.substring(m.end(2));
		return new Result("image/svg+xml", cleaned.getBytes(StandardCharsets.UTF_8), true);
	}

	private static boolean fullSize(String width, String height, String svgTag) {
		if ("100%".equals(width) && "100%".equals(height)) {
			return true;
		}
		Matcher box = VIEW_BOX.matcher(svgTag);
		if (width == null || height == null || !box.find()) {
			return false;
		}
		try {
			return Double.parseDouble(box.group(1)) == 0 && Double.parseDouble(box.group(2)) == 0
					&& number(width) >= Double.parseDouble(box.group(3))
					&& number(height) >= Double.parseDouble(box.group(4));
		}
		catch (NumberFormatException ex) {
			return false;
		}
	}

	private static double number(String value) {
		return Double.parseDouble(value.replaceAll("px$", ""));
	}

	private static boolean isZero(String value) {
		if (value == null) {
			return true;
		}
		try {
			return number(value) == 0;
		}
		catch (NumberFormatException ex) {
			return false;
		}
	}

	private static String attribute(String attributes, String name) {
		Matcher m = Pattern.compile("(?:^|\\s)" + Pattern.quote(name) + "\\s*=\\s*[\"']([^\"']*)[\"']",
				Pattern.CASE_INSENSITIVE).matcher(attributes);
		return m.find() ? m.group(1).trim() : null;
	}

	// ---- pixels ----

	private static int distance(int a, int b) {
		return Math.max(Math.abs(red(a) - red(b)), Math.max(Math.abs(green(a) - green(b)), Math.abs(blue(a) - blue(b))));
	}

	private static int alpha(int p) {
		return (p >>> 24) & 0xff;
	}

	private static int red(int p) {
		return (p >> 16) & 0xff;
	}

	private static int green(int p) {
		return (p >> 8) & 0xff;
	}

	private static int blue(int p) {
		return p & 0xff;
	}

	private static int clamp(int v) {
		return Math.max(0, Math.min(255, v));
	}

}
