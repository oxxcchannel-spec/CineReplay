package ru.pechenkanow.cinereplay;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Все настройки мода. Хранятся в config/cinereplay.json, редактируются экраном настроек.
 */
public class CineConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static CineConfig INSTANCE = new CineConfig();

    // ---------- Запись ----------
    /** Автоматически начинать запись при входе на сервер. */
    public boolean autoRecordMultiplayer = false;
    /** Автоматически начинать запись в одиночной игре. */
    public boolean autoRecordSingleplayer = false;
    /** Записывать голос Simple Voice Chat (других игроков). */
    public boolean recordVoice = true;
    /** Записывать свой микрофон (SVC). */
    public boolean recordOwnVoice = true;
    /** Показывать индикатор записи (красная точка + таймер). */
    public boolean showRecordingIndicator = true;
    /** Угол индикатора: 0 - левый верх, 1 - правый верх, 2 - левый низ, 3 - правый низ. */
    public int indicatorCorner = 0;
    /** Записывать звуки, которые твой клиент предсказывает сам (шаги, ломание блоков). */
    public boolean recordLocalSounds = true;
    /** Шаблон имени файла. %server% %date% %time% */
    /** Шаблон имени файла: %server% %ip% %player% %world% %date% %time% %hm% */
    public String fileNameTemplate = "%date%_%hm%_%server%";
    /** Сжатие при сохранении записи: 1 - быстро (по умолчанию), 9 - максимально (долго). */
    public int recordingCompression = 1;
    /** Звук/уведомление при старте и остановке записи. */
    public boolean notifyInChat = true;

    // ---------- Воспроизведение ----------
    public float defaultReplaySpeed = 1.0f;
    /** Громкость голоса SVC в реплее (0..2). */
    public float voiceVolume = 1.0f;
    /** Дистанция слышимости голоса, если в записи нет своей. */
    public float voiceDefaultDistance = 48f;
    /** Принимать ресурспаки сервера из записи. */
    /** Применять ресурспаки сервера в реплее. Выключено: иначе вход/выход из реплея ждёт перезагрузку ресурсов. */
    public boolean replayServerResourcePacks = false;
    /** Пространства имён custom payload, которые выкидываются при просмотре (чтобы моды не пытались подключиться к серверу). */
    public List<String> droppedPayloadNamespaces = new ArrayList<>(List.of("voicechat"));
    /** Показывать чат из записи. */
    public boolean replayShowChat = true;
    /** Пропускать частицы и звуки во время перемотки (быстрее). */
    public boolean skipEffectsWhileSeeking = true;
    /** Как часто делать снимок мира во время просмотра (для быстрой перемотки назад), секунд. */
    public int snapshotIntervalSec = 30;
    /** Сколько памяти можно занять снимками, МБ. */
    public int snapshotMemoryMb = 384;
    /** Показывать траекторию камеры в мире. */
    public boolean showPathInWorld = true;

    // ---------- Камера ----------
    public float cameraSpeed = 10.0f;          // блоков в секунду
    public float cameraSpeedMultiplierFast = 4.0f; // с зажатым спринтом
    public boolean cameraSmoothing = true;     // инерция
    public float cameraSmoothness = 0.82f;     // 0..0.97
    public float rollStep = 45f;               // градусов в секунду при зажатой клавише
    public float fovStep = 30f;                // градусов в секунду
    public boolean interpolateCatmullRom = true;
    /** Тряска камеры при проигрывании траектории (0..3). */
    public float cameraShake = 0f;
    /** Не выгружать чанки в реплее (можно летать дальше записавшего игрока). */
    public boolean replayKeepChunks = true;
    /** Минимальный радиус хранения чанков в реплее. */
    public int replayChunkRadius = 32;

    // ---------- Рендер ----------
    public String ffmpegPath = "ffmpeg";
    public int renderFps = 60;
    public int renderCrf = 18;
    public String renderPreset = "veryfast";
    /** Кодировщик: auto - сам выберет самый быстрый (видеокарта, если есть). */
    public String renderCodec = "auto";
    /** auto / gpu / cpu */
    public String renderEncoderMode = "auto";
    /** fast / balanced / quality */
    public String renderQuality = "balanced";
    public boolean renderHideHud = true;
    public boolean renderExportVoice = true;
    public boolean renderPngSequenceIfNoFfmpeg = true;

    public static CineConfig get() {
        return INSTANCE;
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("cinereplay.json");
    }

    public static void load() {
        Path f = file();
        if (Files.exists(f)) {
            try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                CineConfig c = GSON.fromJson(r, CineConfig.class);
                if (c != null) {
                    if (c.droppedPayloadNamespaces == null) c.droppedPayloadNamespaces = new ArrayList<>(List.of("voicechat"));
                    if (c.renderCodec == null || c.renderCodec.equals("libx264")) c.renderCodec = "auto"; // старое значение мешало выбрать видеокарту
                    if (c.renderEncoderMode == null) c.renderEncoderMode = "auto";
                    if (c.renderQuality == null) c.renderQuality = "balanced";
                    if ("%date%_%time%_%server%".equals(c.fileNameTemplate)) c.fileNameTemplate = "%date%_%hm%_%server%";
                    if (c.recordingCompression < 1 || c.recordingCompression > 9) c.recordingCompression = 1;
                    INSTANCE = c;
                }
            } catch (Exception e) {
                CineReplay.LOGGER.error("Не удалось прочитать конфиг, использую значения по умолчанию", e);
            }
        }
        save();
    }

    public static void save() {
        try {
            Files.createDirectories(file().getParent());
            try (Writer w = Files.newBufferedWriter(file(), StandardCharsets.UTF_8)) {
                GSON.toJson(INSTANCE, w);
            }
        } catch (Exception e) {
            CineReplay.LOGGER.error("Не удалось сохранить конфиг", e);
        }
    }
}
