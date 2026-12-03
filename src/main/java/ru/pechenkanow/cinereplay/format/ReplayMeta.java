package ru.pechenkanow.cinereplay.format;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.util.ArrayList;
import java.util.List;

/**
 * meta.json внутри файла реплея.
 */
public class ReplayMeta {
    public static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public int formatVersion = ReplayFormat.FORMAT_VERSION;
    public String modVersion = "";
    public String mcVersion = "";
    public int protocolVersion;
    public String serverName = "";
    public String serverAddress = "";
    public boolean singleplayer;
    public long startedAt;          // epoch ms
    public long durationMs;
    public String playerName = "";
    public String playerUuid = "";
    /** Измерение, в котором началась запись (overworld / the_nether / the_end). */
    public String dimension = "";
    public boolean startedWithSnapshot;
    public boolean hasVoice;
    public int voicePacketCount;
    public List<Marker> markers = new ArrayList<>();

    public static class Marker {
        public long timeMs;
        public String name;

        public Marker() {
        }

        public Marker(long timeMs, String name) {
            this.timeMs = timeMs;
            this.name = name;
        }
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    public static ReplayMeta fromJson(String json) {
        ReplayMeta m = GSON.fromJson(json, ReplayMeta.class);
        if (m.markers == null) m.markers = new ArrayList<>();
        return m;
    }
}
