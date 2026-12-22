package com.tungsten.fcl.util;

import static com.tungsten.fclcore.util.Logging.LOG;

import android.content.Context;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatDialog;

import com.tungsten.fcl.R;
import com.tungsten.fcl.game.FCLGameRepository;
import com.tungsten.fcl.setting.Profile;
import com.tungsten.fcl.setting.Profiles;
import com.tungsten.fcl.ui.TaskDialog;
import com.tungsten.fcl.ui.download.version.VersionInstallInfoPage;
import com.tungsten.fclcore.download.ComponentRemoteVersion;
import com.tungsten.fclcore.download.ComponentVersionList;
import com.tungsten.fclcore.download.DefaultDependencyManager;
import com.tungsten.fclcore.download.GameBuilder;
import com.tungsten.fclcore.game.GameComponentType;
import com.tungsten.fclcore.task.Schedulers;
import com.tungsten.fclcore.task.Task;
import com.tungsten.fclcore.task.TaskExecutor;
import com.tungsten.fclcore.task.TaskListener;
import com.tungsten.fcllibrary.component.dialog.FCLAlertDialog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.logging.Level;

/**
 * Кнопка «Inject UnrealNoob Client».
 * <p>
 * Одним нажатием:
 * <ol>
 *     <li>скачивает и устанавливает Minecraft 1.21.11 с последним Fabric Loader (версия {@link #VERSION_NAME});</li>
 *     <li>создаёт папку {@code mods} этой версии;</li>
 *     <li>кладёт в неё Fabric API (последний билд под 1.21.11 с Modrinth) и UnrealNoob v4 из assets;</li>
 *     <li>выбирает версию в лаунчере.</li>
 * </ol>
 * Повторное нажатие работает как «починить/обновить»: игра заново не качается,
 * докачивается только недостающий Fabric API, а клиент перезаписывается копией из assets.
 */
public final class UnrealClientInstaller {

    public static final String GAME_VERSION = "1.21.11";
    public static final String VERSION_NAME = "UnrealNoob-" + GAME_VERSION;

    /** Каталог и имя jar в assets (FCL/src/main/assets/unrealnoob/). */
    private static final String CLIENT_ASSET_DIR = "unrealnoob";
    private static final String CLIENT_FILE_NAME = "unrealnooonmeV4-4_0_0_mc1_21_11.jar";
    /** Старые сборки клиента с таким префиксом удаляются из mods, иначе будет дубль мода unreal_noob_me. */
    private static final String CLIENT_FILE_PREFIX = "unrealnoo";

    /** Защита от двойного нажатия; трогается только из UI-потока. */
    private static boolean running = false;

    private UnrealClientInstaller() {
    }

    public static void start(Context context) {
        if (running) {
            return;
        }
        Profile profile = Profiles.getSelectedProfile();
        FCLGameRepository repository = profile.getRepository();
        if (!repository.isLoaded()) {
            Toast.makeText(context, R.string.unreal_inject_repo_loading, Toast.LENGTH_SHORT).show();
            return;
        }

        DefaultDependencyManager dependency = profile.getDependency();
        ComponentVersionList<?> loaderList = dependency.getVersionList(GameComponentType.FABRIC);
        ComponentVersionList<?> apiList = dependency.getVersionList(GameComponentType.FABRIC_API);
        String refreshing = context.getString(R.string.version_list_refreshing);

        Task<Void> install;
        if (!repository.hasVersion(VERSION_NAME)) {
            // Первый запуск: 1.21.11 + Fabric Loader + Fabric API одним сборщиком, как на странице установки.
            install = Task.allOf(
                            loaderList.loadAsync(GAME_VERSION).setName(refreshing),
                            apiList.loadAsync(GAME_VERSION).setName(refreshing))
                    .thenComposeAsync(() -> {
                        GameBuilder builder = dependency.gameBuilder();
                        builder.name(VERSION_NAME);
                        builder.gameVersion(GAME_VERSION);
                        builder.version(newest(loaderList, "Fabric Loader"));
                        builder.version(newest(apiList, "Fabric API"));
                        return builder.buildAsync().thenRunAsync(() -> {
                        });
                    });
        } else {
            // Версия уже есть: докачиваем Fabric API, только если его нет в mods.
            install = apiList.loadAsync(GAME_VERSION).setName(refreshing)
                    .thenComposeAsync(() -> {
                        if (hasFabricApi(modsDir(repository))) {
                            return Task.runAsync(() -> {
                            });
                        }
                        ComponentRemoteVersion api = newest(apiList, "Fabric API");
                        return api.getInstallTask(dependency, repository.getVersion(VERSION_NAME))
                                .thenRunAsync(() -> {
                                });
                    });
        }

        Task<Void> task = install
                .thenRunAsync(() -> {
                    repository.refreshVersions();
                    installClientJar(context, modsDir(repository));
                    AddModsInstaller.installIfEnabled(context, modsDir(repository));
                })
                .thenRunAsync(Schedulers.androidUIThread(), () -> profile.setSelectedVersion(VERSION_NAME));

        running = true;
        TaskDialog pane = new TaskDialog(context, new TaskCancellationAction(AppCompatDialog::dismiss));
        pane.setTitle(context.getString(R.string.unreal_inject_title));
        Schedulers.androidUIThread().execute(() -> {
            TaskExecutor executor = task.executor(new TaskListener() {
                @Override
                public void onStop(boolean success, TaskExecutor exec) {
                    Schedulers.androidUIThread().execute(() -> {
                        running = false;
                        if (success) {
                            showDone(context);
                        } else if (exec.getException() != null) {
                            VersionInstallInfoPage.alertFailureMessage(context, exec.getException(), () -> {
                            });
                        }
                    });
                }
            });
            pane.setExecutor(executor);
            pane.show();
            executor.start();
        });
    }

    private static void showDone(Context context) {
        FCLAlertDialog.Builder builder = new FCLAlertDialog.Builder(context);
        builder.setAlertLevel(FCLAlertDialog.AlertLevel.INFO);
        builder.setCancelable(false);
        builder.setMessage(context.getString(R.string.unreal_inject_done, VERSION_NAME));
        builder.setNegativeButton(context.getString(R.string.dialog_positive), () -> {
        });
        builder.create().show();
    }

    /** Самая новая удалённая версия компонента под {@link #GAME_VERSION} (список уже загружен). */
    private static ComponentRemoteVersion newest(ComponentVersionList<?> list, String what) throws IOException {
        return list.getVersions(GAME_VERSION).stream()
                .sorted()
                .findFirst()
                .orElseThrow(() -> new IOException(what + " for Minecraft " + GAME_VERSION + " not found"));
    }

    /** Папка mods версии: учитывает «изоляцию версий» точно так же, как запуск игры. */
    private static File modsDir(FCLGameRepository repository) {
        return new File(repository.getRunDirectory(VERSION_NAME), "mods");
    }

    private static boolean hasFabricApi(File modsDir) {
        File[] files = modsDir.listFiles((dir, name) -> {
            String n = name.toLowerCase(Locale.ROOT);
            return n.startsWith("fabric-api") && n.endsWith(".jar");
        });
        return files != null && files.length > 0;
    }

    /** Копирует UnrealNoob v4 из assets в mods, заменяя прежние сборки клиента. */
    private static void installClientJar(Context context, File modsDir) throws IOException {
        if (!modsDir.isDirectory() && !modsDir.mkdirs()) {
            throw new IOException("Cannot create mods folder: " + modsDir);
        }
        File[] old = modsDir.listFiles((dir, name) -> {
            String n = name.toLowerCase(Locale.ROOT);
            return n.startsWith(CLIENT_FILE_PREFIX) && (n.endsWith(".jar") || n.endsWith(".tmp"));
        });
        if (old != null) {
            for (File file : old) {
                if (!file.delete()) {
                    LOG.log(Level.WARNING, "Cannot delete old client jar: " + file);
                }
            }
        }

        File target = new File(modsDir, CLIENT_FILE_NAME);
        File tmp = new File(modsDir, CLIENT_FILE_NAME + ".tmp");
        try (InputStream in = context.getAssets().open(CLIENT_ASSET_DIR + "/" + CLIENT_FILE_NAME);
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
        }
        if (!tmp.renameTo(target)) {
            throw new IOException("Cannot move " + tmp + " to " + target);
        }
    }
}
