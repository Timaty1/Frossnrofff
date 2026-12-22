package com.tungsten.fcl.util;

import static com.tungsten.fclcore.util.Logging.LOG;

import android.content.Context;

import com.tungsten.fcl.game.FCLGameRepository;
import com.tungsten.fclcore.game.Library;
import com.tungsten.fclcore.game.Version;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.logging.Level;

/**
 * Кнопка «Add mods» в главном меню Minecraft (мод {@code UnrealAddMods}, см. папку UnrealAddMods/).
 * <p>
 * Мод лежит в assets лаунчера. Перед каждым запуском игры лаунчер сам кладёт его в папку {@code mods}
 * версии (настройка включена по умолчанию) или убирает оттуда (настройка выключена).
 * Ставится только туда, где он заработает: Fabric Loader + Minecraft {@link #SUPPORTED_GAME_VERSION}
 * + установленный Fabric API (мод от него зависит; без него Fabric не даст запустить игру).
 */
public final class AddModsInstaller {

    public static final String PREF_KEY = "unrealAddMods";
    public static final String SUPPORTED_GAME_VERSION = "1.21.11";

    private static final String ASSET_PATH = "unrealnoob/unrealnoob-addmods.jar";
    private static final String FILE_NAME = "unrealnoob-addmods.jar";
    private static final String FILE_PREFIX = "unrealnoob-addmods";

    private AddModsInstaller() {
    }

    public static boolean isEnabled(Context context) {
        return context.getSharedPreferences("launcher", Context.MODE_PRIVATE).getBoolean(PREF_KEY, true);
    }

    /** Вызывается перед запуском игры; любые ошибки только логируются и запуск не блокируют. */
    public static void sync(Context context, FCLGameRepository repository, String versionId, Version version) {
        try {
            File modsDir = new File(repository.getRunDirectory(versionId), "mods");
            boolean eligible = isEnabled(context) && isEligible(repository, version, modsDir);
            if (eligible) {
                install(context, modsDir);
            } else {
                remove(modsDir);
            }
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "Add mods sync failed", t);
        }
    }

    /** Установка в уже известную папку mods (после «Inject UnrealNoob Client»). */
    public static void installIfEnabled(Context context, File modsDir) {
        try {
            if (isEnabled(context) && hasFabricApi(modsDir)) {
                install(context, modsDir);
            }
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "Add mods install failed", t);
        }
    }

    private static boolean isEligible(FCLGameRepository repository, Version version, File modsDir) {
        if (!SUPPORTED_GAME_VERSION.equals(repository.getGameVersion(version).orElse(""))) {
            return false;
        }
        boolean fabric = false;
        for (Library library : version.getLibraries()) {
            if (library.getName().startsWith("net.fabricmc:fabric-loader:")) {
                fabric = true;
                break;
            }
        }
        return fabric && hasFabricApi(modsDir);
    }

    private static boolean hasFabricApi(File modsDir) {
        File[] files = modsDir.listFiles((dir, name) -> {
            String n = name.toLowerCase(Locale.ROOT);
            return n.startsWith("fabric-api") && n.endsWith(".jar");
        });
        return files != null && files.length > 0;
    }

    private static void install(Context context, File modsDir) throws IOException {
        if (!modsDir.isDirectory() && !modsDir.mkdirs()) {
            throw new IOException("Cannot create mods folder: " + modsDir);
        }
        File tmp = new File(modsDir, FILE_NAME + ".tmp");
        try (InputStream in = context.getAssets().open(ASSET_PATH);
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
        } catch (IOException e) {
            // Jar не собран и не положен в assets: см. UNREALNOOB.md, шаг «Сборка мода Add mods».
            tmp.delete();
            LOG.log(Level.WARNING, "unrealnoob-addmods.jar is missing in assets, button will not appear", e);
            return;
        }
        File[] old = modsDir.listFiles((dir, name) -> {
            String n = name.toLowerCase(Locale.ROOT);
            return n.startsWith(FILE_PREFIX) && n.endsWith(".jar");
        });
        if (old != null) {
            for (File file : old) {
                file.delete();
            }
        }
        File target = new File(modsDir, FILE_NAME);
        if (!tmp.renameTo(target)) {
            tmp.delete();
            throw new IOException("Cannot move " + tmp + " to " + target);
        }
    }

    private static void remove(File modsDir) {
        File[] old = modsDir.listFiles((dir, name) -> {
            String n = name.toLowerCase(Locale.ROOT);
            return n.startsWith(FILE_PREFIX) && (n.endsWith(".jar") || n.endsWith(".tmp"));
        });
        if (old != null) {
            for (File file : old) {
                if (!file.delete()) {
                    LOG.log(Level.WARNING, "Cannot delete " + file);
                }
            }
        }
    }
}
