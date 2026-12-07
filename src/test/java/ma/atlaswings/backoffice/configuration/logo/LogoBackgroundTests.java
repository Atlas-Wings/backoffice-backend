package ma.atlaswings.backoffice.configuration.logo;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.function.IntBinaryOperator;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

/** A fetched logo loses its plain background; the logo itself is never cut or emptied. */
class LogoBackgroundTests {

	private static final int WHITE = 0xFFFFFFFF;

	private static final int RED = 0xFFD02020;

	@Test
	void whiteBackgroundBecomesTransparent() throws IOException {
		// A red disc (radius 12) on white, 40 x 40.
		byte[] png = png(40, 40, (x, y) -> inDisc(x, y, 20, 20, 12) ? RED : WHITE);

		LogoBackground.Result result = LogoBackground.clean("image/png", png);

		assertThat(result.changed()).isTrue();
		assertThat(result.contentType()).isEqualTo("image/png");
		BufferedImage image = read(result.bytes());
		// Empty margins are trimmed to the disc (25 x 25); the whole disc is kept.
		assertThat(image.getWidth()).isEqualTo(25);
		assertThat(image.getHeight()).isEqualTo(25);
		assertThat(image.getRGB(0, 0) >>> 24).isZero();
		assertThat(image.getRGB(12, 12)).isEqualTo(RED);
		assertThat(image.getRGB(0, 12)).isEqualTo(RED);
	}

	@Test
	void whiteInsideTheLogoIsKept() throws IOException {
		// A red ring with a white hole: the hole is not connected to the border.
		byte[] png = png(40, 40, (x, y) -> inDisc(x, y, 20, 20, 15) && !inDisc(x, y, 20, 20, 7) ? RED : WHITE);

		BufferedImage image = read(LogoBackground.clean("image/png", png).bytes());

		assertThat(image.getRGB(15, 15)).isEqualTo(WHITE);
		assertThat(image.getRGB(0, 0) >>> 24).isZero();
	}

	@Test
	void softEdgeLosesTheWhiteTint() throws IOException {
		// A pink anti-aliased edge pixel (half red, half white) next to the background.
		int pink = 0xFFE89090;
		byte[] png = png(20, 20, (x, y) -> (x >= 5 && x < 15 && y >= 5 && y < 15) ? RED : (x == 4 && y >= 5 && y < 15) ? pink : WHITE);

		BufferedImage image = read(LogoBackground.clean("image/png", png).bytes());

		int edge = image.getRGB(0, 3);
		assertThat(edge >>> 24).isBetween(60, 200);
		assertThat((edge >> 16) & 0xff).isGreaterThan(200);
		assertThat((edge >> 8) & 0xff).isLessThan(100);
	}

	@Test
	void alreadyTransparentIsUnchanged() throws IOException {
		byte[] png = png(40, 40, (x, y) -> inDisc(x, y, 20, 20, 12) ? RED : 0x00000000);

		LogoBackground.Result result = LogoBackground.clean("image/png", png);

		assertThat(result.changed()).isFalse();
		assertThat(result.bytes()).isSameAs(png);
	}

	@Test
	void aBusyBorderIsUnchanged() throws IOException {
		// A photo-like image: the border is not one colour.
		byte[] png = png(40, 40, (x, y) -> 0xFF000000 | (x * 6 << 16) | (y * 6 << 8) | 90);

		assertThat(LogoBackground.clean("image/png", png).changed()).isFalse();
	}

	@Test
	void aWhiteLogoOnWhiteIsUnchanged() throws IOException {
		byte[] png = png(40, 40, (x, y) -> (x == 20 && y == 20) ? 0xFFF0F0F0 : WHITE);

		assertThat(LogoBackground.clean("image/png", png).changed()).isFalse();
	}

	@Test
	void anyColourOfPlainBackgroundWorks() throws IOException {
		int navy = 0xFF102040;
		byte[] png = png(30, 30, (x, y) -> inDisc(x, y, 15, 15, 8) ? 0xFFFFCC00 : navy);

		BufferedImage image = read(LogoBackground.clean("image/png", png).bytes());

		assertThat(image.getRGB(0, 0) >>> 24).isZero();
		assertThat(image.getRGB(8, 8)).isEqualTo(0xFFFFCC00);
	}

	@Test
	void jpegBecomesPng() throws IOException {
		BufferedImage rgb = new BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < 40; y++) {
			for (int x = 0; x < 40; x++) {
				rgb.setRGB(x, y, (x >= 10 && x < 30 && y >= 10 && y < 30) ? 0x202080 : 0xFFFFFF);
			}
		}
		ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
		ImageIO.write(rgb, "jpeg", jpeg);

		LogoBackground.Result result = LogoBackground.clean("image/jpeg", jpeg.toByteArray());

		assertThat(result.changed()).isTrue();
		assertThat(result.contentType()).isEqualTo("image/png");
		BufferedImage image = read(result.bytes());
		// The square is 20 wide; JPEG noise may add a pixel on each side, never a halo.
		assertThat(image.getWidth()).isBetween(20, 22);
		assertThat(image.getRGB(image.getWidth() / 2, image.getHeight() / 2) >>> 24).isEqualTo(255);
	}

	@Test
	void icoWithAnEmbeddedPng() throws IOException {
		byte[] png = png(32, 32, (x, y) -> inDisc(x, y, 16, 16, 9) ? RED : WHITE);
		byte[] ico = ico(png, 32, 32, 32);

		LogoBackground.Result result = LogoBackground.clean("image/x-icon", ico);

		assertThat(result.changed()).isTrue();
		assertThat(result.contentType()).isEqualTo("image/png");
		assertThat(read(result.bytes()).getRGB(0, 0) >>> 24).isZero();
	}

	@Test
	void icoWithA32BitBitmap() throws IOException {
		int size = 32;
		ByteBuffer dib = ByteBuffer.allocate(40 + size * size * 4 + size * 4).order(ByteOrder.LITTLE_ENDIAN);
		dib.putInt(40).putInt(size).putInt(size * 2).putShort((short) 1).putShort((short) 32).putInt(0);
		dib.position(40);
		for (int row = 0; row < size; row++) {
			int y = size - 1 - row;
			for (int x = 0; x < size; x++) {
				boolean logo = inDisc(x, y, 16, 16, 9);
				dib.put((byte) (logo ? 0x20 : 0xFF)).put((byte) (logo ? 0x20 : 0xFF)).put((byte) (logo ? 0xD0 : 0xFF))
					.put((byte) 0xFF);
			}
		}
		byte[] ico = ico(dib.array(), size, size, 32);

		LogoBackground.Result result = LogoBackground.clean("image/x-icon", ico);

		assertThat(result.changed()).isTrue();
		BufferedImage image = read(result.bytes());
		assertThat(image.getRGB(0, 0) >>> 24).isZero();
		assertThat(image.getRGB(9, 9)).isEqualTo(0xFFD02020);
	}

	@Test
	void svgLosesOnlyAFullSizeBackgroundRect() {
		String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\">"
				+ "<rect width=\"100\" height=\"100\" fill=\"#fff\"/><circle cx=\"50\" cy=\"50\" r=\"30\" fill=\"red\"/></svg>";

		LogoBackground.Result result = LogoBackground.clean("image/svg+xml", svg.getBytes(StandardCharsets.UTF_8));

		assertThat(result.changed()).isTrue();
		assertThat(new String(result.bytes(), StandardCharsets.UTF_8)).doesNotContain("<rect").contains("<circle");
	}

	@Test
	void svgWithoutABackgroundIsUnchanged() {
		String small = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\">"
				+ "<rect x=\"10\" y=\"10\" width=\"30\" height=\"30\" fill=\"red\"/></svg>";
		String none = "<svg xmlns=\"http://www.w3.org/2000/svg\"><circle r=\"5\"/></svg>";

		assertThat(LogoBackground.clean("image/svg+xml", small.getBytes(StandardCharsets.UTF_8)).changed()).isFalse();
		assertThat(LogoBackground.clean("image/svg+xml", none.getBytes(StandardCharsets.UTF_8)).changed()).isFalse();
	}

	@Test
	void unreadableOrWebpIsUnchanged() {
		byte[] junk = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3 };

		assertThat(LogoBackground.clean("image/png", junk).changed()).isFalse();
		assertThat(LogoBackground.clean("image/webp", junk).changed()).isFalse();
		assertThat(LogoBackground.clean("image/x-icon", new byte[] { 0, 0, 1, 0, 1, 0 }).changed()).isFalse();
	}

	private static boolean inDisc(int x, int y, int cx, int cy, int r) {
		return (x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r;
	}

	static byte[] png(int width, int height, IntBinaryOperator pixel) throws IOException {
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				image.setRGB(x, y, pixel.applyAsInt(x, y));
			}
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(image, "png", out);
		return out.toByteArray();
	}

	private static byte[] ico(byte[] data, int width, int height, int bpp) {
		ByteBuffer ico = ByteBuffer.allocate(6 + 16 + data.length).order(ByteOrder.LITTLE_ENDIAN);
		ico.putShort((short) 0).putShort((short) 1).putShort((short) 1);
		ico.put((byte) width).put((byte) height).put((byte) 0).put((byte) 0).putShort((short) 1).putShort((short) bpp)
			.putInt(data.length).putInt(22);
		ico.put(data);
		return ico.array();
	}

	private static BufferedImage read(byte[] bytes) throws IOException {
		return ImageIO.read(new ByteArrayInputStream(bytes));
	}

}
