package ru.pechenkanow.cinereplay.replay;

import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.common.ClientboundTransferPacket;
import net.minecraft.network.protocol.common.custom.BrandPayload;
import net.minecraft.network.protocol.game.*;
import net.minecraft.world.scores.DisplaySlot;
import ru.pechenkanow.cinereplay.format.ReplayFormat;
import ru.pechenkanow.cinereplay.net.PacketCodec;

import java.net.URI;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Распознаёт сервер по содержимому записи (для старых реплеев, где имя сервера не сохранилось):
 * заголовок табличку справа (scoreboard), шапка/подвал таба, адреса сайтов в них, ссылка на ресурспак.
 * Читает только начало записи и только маленькие пакеты - быстро.
 */
public final class ServerDetector {
    private ServerDetector() {
    }

    /** Что удалось найти в записи. */
    public static class Found {
        public String sidebar = "";
        public String tabHeader = "";
        public String domain = "";
        public String brand = "";

        public boolean isEmpty() {
            return sidebar.isEmpty() && tabHeader.isEmpty() && domain.isEmpty();
        }
    }

    private static final Pattern DOMAIN = Pattern.compile(
            "(?i)\\b((?:[a-z0-9](?:[a-z0-9-]{0,40}[a-z0-9])?\\.)+(?:ru|net|com|org|su|kz|me|fun|pro|gg|xyz|online|club|io|uk|de|ua|by|space|site|world|top|eu|us|cc|games|host|mc))\\b");
    private static final Set<String> NOT_SERVER = Set.of("discord.gg", "discord.com", "vk.com", "vk.ru", "t.me", "youtube.com", "youtu.be",
            "twitch.tv", "boosty.to", "donationalerts.com", "tiktok.com", "instagram.com", "github.com", "telegram.me", "minecraft.net",
            "mojang.com", "google.com", "dropbox.com", "mediafire.com", "vk.me", "minecraft.me");

    private static ProtocolInfo<ClientGamePacketListener> playCodec;

    private static synchronized ProtocolInfo<ClientGamePacketListener> play() {
        if (playCodec == null) {
            RegistryAccess access = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
            playCodec = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(access));
        }
        return playCodec;
    }

    public static Found scan(Path replay) {
        Found f = new Found();
        Map<String, String> objectives = new HashMap<>();
        String sidebarObjective = null;
        List<String> texts = new ArrayList<>();
        String packHost = null;
        int decoded = 0;
        try (ReplayFile file = new ReplayFile(replay); ReplayFile.PacketReader r = file.openPackets()) {
            ReplayFile.Entry e;
            while ((e = r.next()) != null) {
                if (e.timeMs() > 180_000 || decoded > 60_000) break;
                byte[] d = e.data();
                if (d == null || d.length > 6000) continue; // чанки и прочее крупное не нужны
                Packet<?> p;
                try {
                    if (e.kind() == ReplayFormat.KIND_CONFIG) p = PacketCodec.decode(PacketCodec.config(), d);
                    else if (e.kind() == ReplayFormat.KIND_PLAY) p = PacketCodec.decode(play(), d);
                    else continue;
                } catch (Throwable t) {
                    continue; // пакет зависит от реестров сервера - пропускаем
                }
                decoded++;
                if (p instanceof ClientboundTabListPacket tab) {
                    String h = clean(tab.header());
                    if (!h.isEmpty() && f.tabHeader.isEmpty()) f.tabHeader = firstLine(h);
                    texts.add(h);
                    texts.add(clean(tab.footer()));
                } else if (p instanceof ClientboundSetObjectivePacket obj) {
                    if (obj.getMethod() != ClientboundSetObjectivePacket.METHOD_REMOVE) {
                        String name = clean(obj.getDisplayName());
                        objectives.put(obj.getObjectiveName(), name);
                        texts.add(name);
                    }
                } else if (p instanceof ClientboundSetDisplayObjectivePacket disp) {
                    if (disp.getSlot() == DisplaySlot.SIDEBAR && disp.getObjectiveName() != null) sidebarObjective = disp.getObjectiveName();
                } else if (p instanceof ClientboundSetPlayerTeamPacket team) {
                    // Строки табло на серверах часто сделаны командами - адрес сайта обычно там
                    team.getParameters().ifPresent(pr -> {
                        texts.add(clean(pr.getPlayerPrefix()) + clean(pr.getPlayerSuffix()));
                    });
                } else if (p instanceof ClientboundSetScorePacket sc) {
                    // Строки табло (owner - часто сам текст строки, display - красивый текст)
                    texts.add(sc.owner().replaceAll("§.", ""));
                    sc.display().ifPresent(c -> texts.add(clean(c)));
                } else if (p instanceof ClientboundResourcePackPushPacket rp) {
                    try {
                        packHost = URI.create(rp.url()).getHost();
                    } catch (Exception ignored) {
                    }
                } else if (p instanceof ClientboundCustomPayloadPacket cp && cp.payload() instanceof BrandPayload b) {
                    f.brand = b.brand();
                } else if (p instanceof ClientboundTransferPacket tr) {
                    texts.add(tr.host());
                }
                if (sidebarObjective != null && objectives.containsKey(sidebarObjective) && !f.tabHeader.isEmpty() && e.timeMs() > 20_000) break;
            }
        } catch (Throwable ignored) {
        }
        if (sidebarObjective != null) f.sidebar = objectives.getOrDefault(sidebarObjective, "");
        if (f.sidebar.isEmpty() && objectives.size() == 1) f.sidebar = objectives.values().iterator().next();
        f.sidebar = firstLine(f.sidebar);
        // Адрес сервера в тексте: чаще всего встречающийся, приоритет play./mc.
        Map<String, Integer> counts = new HashMap<>();
        for (String t : texts) {
            Matcher m = DOMAIN.matcher(t);
            while (m.find()) {
                String dom = m.group(1).toLowerCase(Locale.ROOT);
                if (NOT_SERVER.contains(base(dom)) || NOT_SERVER.contains(dom)) continue;
                counts.merge(dom, dom.startsWith("play.") || dom.startsWith("mc.") ? 3 : 1, Integer::sum);
            }
        }
        final String ph = packHost;
        if (ph != null && !NOT_SERVER.contains(base(ph)) && !ph.matches("[0-9.]+")
                && counts.keySet().stream().anyMatch(k -> base(k).equals(base(ph)))) {
            counts.merge(ph.toLowerCase(Locale.ROOT), 1, Integer::sum);
        }
        f.domain = counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");
        return f;
    }

    /** Текст без цветовых кодов и украшений. */
    static String clean(Component c) {
        if (c == null) return "";
        return c.getString().replaceAll("§.", "").replace(' ', ' ').trim();
    }

    static String firstLine(String s) {
        for (String line : s.split("\\R")) {
            String l = line.replaceAll("[\\p{So}\\p{Sk}|•·★☆♦♥♠♣▪▫■□▶◀►◄»«⚡✦✧❖⬥⬦]+", " ").replaceAll("\\s+", " ").trim();
            l = l.replaceAll("^[-=_~*.:\\s]+|[-=_~*.:\\s]+$", "");
            if (l.length() >= 2) return l.length() > 32 ? l.substring(0, 32).trim() : l;
        }
        return "";
    }

    /** Домен второго уровня: play.mc-webcraft.ru -> mc-webcraft.ru */
    public static String base(String host) {
        if (host == null) return "";
        String h = host.toLowerCase(Locale.ROOT).replaceFirst(":\\d+$", "");
        String[] parts = h.split("\\.");
        if (parts.length <= 2) return h;
        return parts[parts.length - 2] + "." + parts[parts.length - 1];
    }
}
