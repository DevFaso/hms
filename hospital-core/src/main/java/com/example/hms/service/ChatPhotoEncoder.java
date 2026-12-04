package com.example.hms.service;

import com.example.hms.utility.MessageUtil;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import java.io.InputStream;

final class ChatPhotoEncoder {
    private static final long MAX_PIXELS = 25_000_000L;

    private ChatPhotoEncoder() {}

    static byte[] encode(InputStream input, String format) throws IOException {
        try (var stream = ImageIO.createImageInputStream(input)) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IllegalArgumentException(MessageUtil.resolveOrRaw("file.photo.unsupported"));
            var reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS) {
                    throw new IllegalArgumentException(MessageUtil.resolveOrRaw("file.photo.tooLarge"));
                }
                var decoded = reader.read(0);
                int type = decoded.getColorModel().hasAlpha() && !"JPEG".equals(format)
                        ? java.awt.image.BufferedImage.TYPE_INT_ARGB : java.awt.image.BufferedImage.TYPE_INT_RGB;
                var image = new java.awt.image.BufferedImage(decoded.getWidth(), decoded.getHeight(), type);
                var graphics = image.createGraphics();
                try {
                    graphics.drawImage(decoded, 0, 0, null);
                } finally {
                    graphics.dispose();
                }
                var output = new ByteArrayOutputStream();
                if (!ImageIO.write(image, format, output)) throw new IOException("No chat image writer");
                return output.toByteArray();
            } finally {
                reader.dispose();
            }
        } catch (javax.imageio.IIOException malformed) {
            throw new IllegalArgumentException(MessageUtil.resolveOrRaw("file.photo.unsupported"), malformed);
        }
    }
}
