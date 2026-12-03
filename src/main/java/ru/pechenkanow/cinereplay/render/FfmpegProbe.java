package ru.pechenkanow.cinereplay.render;

import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.CineReplay;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Проверяет ffmpeg перед рендером и выбирает самый быстрый рабочий кодировщик:
 * сначала аппаратные (видеокарта NVIDIA/AMD/Intel - в разы быстрее и не грузят процессор),
 * потом libx264 и запасные варианты. Каждый кандидат реально проверяется пробным кодированием.
 */
public final class FfmpegProbe {
    public record Result(boolean ok, String path, String encoder, List<String> qualityArgs, String error, boolean hardware) {
    }

    private static Result cached;
    private static String cachedKey;

    private FfmpegProbe() {
    }

    /** Путь из настроек без кавычек и пробелов по краям. */
    public static String cleanPath() {
        String p = CineConfig.get().ffmpegPath == null ? "ffmpeg" : CineConfig.get().ffmpegPath.trim();
        if (p.length() >= 2 && p.startsWith("\"") && p.endsWith("\"")) p = p.substring(1, p.length() - 1).trim();
        if (p.isEmpty()) p = "ffmpeg";
        return p;
    }

    public static void invalidate() {
        cached = null;
    }

    public static synchronized Result probe() {
        CineConfig cfg = CineConfig.get();
        String key = cleanPath() + "|" + cfg.renderEncoderMode + "|" + cfg.renderQuality + "|" + cfg.renderCrf + "|" + cfg.renderCodec;
        if (cached != null && key.equals(cachedKey)) return cached;
        Result r = probeUncached();
        cached = r;
        cachedKey = key;
        return r;
    }

    private static Result probeUncached() {
        String path = cleanPath();
        String encoders;
        try {
            Process proc = new ProcessBuilder(path, "-hide_banner", "-encoders").redirectErrorStream(true).start();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream in = proc.getInputStream()) {
                in.transferTo(bos);
            }
            if (!proc.waitFor(15, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                return new Result(false, path, null, List.of(), "ffmpeg не ответил", false);
            }
            encoders = bos.toString();
        } catch (Exception e) {
            return new Result(false, path, null, List.of(), "не удалось запустить ffmpeg: " + e.getMessage(), false);
        }
        CineConfig cfg = CineConfig.get();
        List<String> candidates = new ArrayList<>();
        if (cfg.renderCodec != null && !cfg.renderCodec.isBlank() && !"auto".equalsIgnoreCase(cfg.renderCodec.trim())) {
            candidates.add(cfg.renderCodec.trim());
        }
        String mode = cfg.renderEncoderMode == null ? "auto" : cfg.renderEncoderMode;
        if (!mode.equals("cpu")) candidates.addAll(List.of("h264_nvenc", "h264_amf", "h264_qsv"));
        if (!mode.equals("gpu") || candidates.isEmpty()) candidates.addAll(List.of("libx264", "h264_mf", "libopenh264", "mpeg4"));
        else candidates.addAll(List.of("libx264", "h264_mf", "libopenh264", "mpeg4")); // запасные, если видеокарта не подошла

        for (String enc : candidates) {
            if (!hasEncoder(encoders, enc)) continue;
            List<String> q = qualityArgs(enc, cfg);
            if (!testEncode(path, enc, q)) {
                CineReplay.LOGGER.info("ffmpeg: кодировщик {} есть, но не работает на этом ПК - пропускаю", enc);
                continue;
            }
            boolean hw = enc.endsWith("_nvenc") || enc.endsWith("_amf") || enc.endsWith("_qsv");
            CineReplay.LOGGER.info("ffmpeg: {}, кодировщик {}{}", path, enc, hw ? " (видеокарта)" : "");
            return new Result(true, path, enc, q, null, hw);
        }
        return new Result(false, path, null, List.of(), "в этом ffmpeg нет рабочего кодировщика видео (нужен libx264, nvenc, amf, qsv, h264_mf, libopenh264 или mpeg4)", false);
    }

    /** Параметры качества под конкретный кодировщик. */
    static List<String> qualityArgs(String enc, CineConfig cfg) {
        String q = cfg.renderQuality == null ? "balanced" : cfg.renderQuality;
        int crf = cfg.renderCrf;
        List<String> a = new ArrayList<>();
        switch (enc) {
            case "libx264", "libx265" -> {
                String preset = switch (q) {
                    case "fast" -> "ultrafast";
                    case "quality" -> "medium";
                    default -> "veryfast";
                };
                a.addAll(List.of("-preset", preset, "-crf", String.valueOf(crf), "-threads", "0"));
            }
            case "h264_nvenc" -> {
                String preset = switch (q) {
                    case "fast" -> "p1";
                    case "quality" -> "p6";
                    default -> "p4";
                };
                a.addAll(List.of("-preset", preset, "-rc", "vbr", "-cq", String.valueOf(crf + 2), "-b:v", "0"));
            }
            case "h264_amf" -> {
                String quality = switch (q) {
                    case "fast" -> "speed";
                    case "quality" -> "quality";
                    default -> "balanced";
                };
                a.addAll(List.of("-quality", quality, "-rc", "cqp", "-qp_i", String.valueOf(crf), "-qp_p", String.valueOf(crf + 2)));
            }
            case "h264_qsv" -> {
                String preset = switch (q) {
                    case "fast" -> "veryfast";
                    case "quality" -> "slow";
                    default -> "medium";
                };
                a.addAll(List.of("-preset", preset, "-global_quality", String.valueOf(crf + 2)));
            }
            case "mpeg4" -> a.addAll(List.of("-q:v", "2"));
            default -> a.addAll(List.of("-b:v", "30M"));
        }
        return a;
    }

    /** Пробное кодирование двух чёрных кадров - проверяет, что кодировщик реально работает. */
    private static boolean testEncode(String path, String enc, List<String> q) {
        try {
            List<String> cmd = new ArrayList<>(List.of(path, "-hide_banner", "-loglevel", "error",
                    "-f", "rawvideo", "-pix_fmt", "rgba", "-s", "256x256", "-r", "30", "-i", "-",
                    "-frames:v", "2", "-c:v", enc));
            cmd.addAll(q);
            cmd.addAll(List.of("-pix_fmt", "yuv420p", "-f", "null", "-"));
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            Thread drain = new Thread(() -> {
                try (InputStream in = p.getInputStream()) {
                    in.transferTo(OutputStream.nullOutputStream());
                } catch (Exception ignored) {
                }
            });
            drain.setDaemon(true);
            drain.start();
            try (OutputStream out = p.getOutputStream()) {
                byte[] frame = new byte[256 * 256 * 4];
                out.write(frame);
                out.write(frame);
            } catch (Exception ignored) {
            }
            if (!p.waitFor(20, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean hasEncoder(String list, String name) {
        for (String line : list.split("\\R")) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length >= 2 && parts[1].equals(name)) return true;
        }
        return false;
    }
}
