package com.unrealnoob.addmods;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Экран «Add mods»: поиск по Modrinth (Fabric, текущая версия игры, клиентские моды),
 * кнопка Install у каждой строки. Постранично, без собственных списковых виджетов,
 * чтобы не зависеть от внутренностей Minecraft.
 */
public final class AddModsScreen extends Screen {

    private static final int ROW_H = 34;
    private static final int TOP = 50;

    private enum Mark { BUSY, LOADED, SAVED, FAILED }

    private final Screen parent;
    private final Map<String, Mark> marks = new ConcurrentHashMap<>();

    private String query = "";
    private int page = 0;
    private int perPage = 5;
    private List<ModrinthApi.Project> results = new ArrayList<>();
    private int total = 0;
    private volatile boolean loading = false;
    private volatile String status = "";
    private boolean firstLoadDone = false;

    private TextFieldWidget field;

    public AddModsScreen(Screen parent) {
        super(Text.literal(tr("Add mods", "Добавить моды")));
        this.parent = parent;
    }

    static String tr(String en, String ru) {
        String lang = MinecraftClient.getInstance().options.language;
        return lang != null && lang.toLowerCase().startsWith("ru") ? ru : en;
    }

    private int panelWidth() {
        return Math.min(this.width - 16, 380);
    }

    private int panelLeft() {
        return (this.width - panelWidth()) / 2;
    }

    @Override
    protected void init() {
        perPage = Math.max(1, Math.min(6, (this.height - TOP - 52) / ROW_H));
        buildWidgets();
        if (!firstLoadDone) {
            firstLoadDone = true;
            search(0);
        }
    }

    private void buildWidgets() {
        int left = panelLeft();
        int w = panelWidth();

        field = new TextFieldWidget(this.textRenderer, left, 22, w - 70, 20, Text.literal(""));
        field.setMaxLength(64);
        field.setText(query);
        field.setPlaceholder(Text.literal(tr("Search mods on Modrinth", "Поиск модов на Modrinth")));
        field.setChangedListener(s -> query = s);
        addDrawableChild(field);

        addDrawableChild(ButtonWidget.builder(Text.literal(tr("Search", "Найти")), b -> search(0))
                .dimensions(left + w - 66, 22, 66, 20).build());

        int shown = results.size();
        for (int i = 0; i < shown; i++) {
            ModrinthApi.Project p = results.get(i);
            Mark mark = marks.get(p.id());
            boolean installed = mark == null && ModInstaller.isInstalled(p.id());
            String label;
            boolean active = false;
            if (mark == Mark.BUSY) {
                label = "...";
            } else if (mark == Mark.LOADED) {
                label = tr("Active", "Активен");
            } else if (mark == Mark.SAVED || installed) {
                label = tr("Saved", "Сохранён");
            } else if (mark == Mark.FAILED) {
                label = tr("Retry", "Ещё раз");
                active = true;
            } else {
                label = tr("Install", "Скачать");
                active = true;
            }
            ButtonWidget install = ButtonWidget.builder(Text.literal(label), b -> install(p))
                    .dimensions(left + w - 66, TOP + i * ROW_H + 6, 66, 20).build();
            install.active = active;
            addDrawableChild(install);
        }

        int footer = this.height - 26;
        ButtonWidget prev = ButtonWidget.builder(Text.literal("<"), b -> search(page - 1))
                .dimensions(left, footer, 40, 20).build();
        prev.active = page > 0 && !loading;
        addDrawableChild(prev);

        ButtonWidget next = ButtonWidget.builder(Text.literal(">"), b -> search(page + 1))
                .dimensions(left + w - 40, footer, 40, 20).build();
        next.active = (page + 1) * perPage < total && !loading;
        addDrawableChild(next);

        addDrawableChild(ButtonWidget.builder(Text.literal(tr("Done", "Готово")), b -> close())
                .dimensions(this.width / 2 - 50, footer, 100, 20).build());
    }

    private void search(int newPage) {
        if (loading) {
            return;
        }
        loading = true;
        status = tr("Searching...", "Поиск...");
        page = Math.max(0, newPage);
        final String q = query;
        final int offset = page * perPage;
        final int limit = perPage;
        final MinecraftClient client = MinecraftClient.getInstance();
        Thread t = new Thread(() -> {
            try {
                ModrinthApi.SearchResult r = ModrinthApi.search(q, offset, limit, ModInstaller.gameVersion());
                client.execute(() -> {
                    results = new ArrayList<>(r.hits());
                    total = r.total();
                    status = r.hits().isEmpty() ? tr("Nothing found", "Ничего не найдено") : "";
                    loading = false;
                    if (client.currentScreen == this) {
                        clearAndInit();
                    }
                });
            } catch (Exception e) {
                UnrealAddModsClient.LOGGER.warn("[AddMods] search failed", e);
                client.execute(() -> {
                    status = tr("Network error: ", "Ошибка сети: ") + e.getMessage();
                    loading = false;
                    if (client.currentScreen == this) {
                        clearAndInit();
                    }
                });
            }
        }, "UnrealAddMods-search");
        t.setDaemon(true);
        t.start();
    }

    private void install(ModrinthApi.Project project) {
        if (marks.get(project.id()) == Mark.BUSY) {
            return;
        }
        marks.put(project.id(), Mark.BUSY);
        status = tr("Downloading ", "Скачиваю ") + project.title() + "...";
        clearAndInit();
        final MinecraftClient client = MinecraftClient.getInstance();
        Thread t = new Thread(() -> {
            ModInstaller.Result r = ModInstaller.install(project, client);
            client.execute(() -> {
                Mark mark = switch (r.state()) {
                    case LOADED -> Mark.LOADED;
                    case SAVED -> Mark.SAVED;
                    case FAILED -> Mark.FAILED;
                };
                marks.put(project.id(), mark);
                status = r.message();
                if (client.currentScreen == this) {
                    clearAndInit();
                }
            });
        }, "UnrealAddMods-install");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void close() {
        MinecraftClient.getInstance().setScreen(parent);
    }

    /** Фон рисуем сами в render(); штатный (с размытием) не вызываем, чтобы не словить «blur дважды за кадр». */
    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, this.width, this.height, 0xE0101018);

        context.drawCenteredTextWithShadow(this.textRenderer, this.title, this.width / 2, 8, 0xFFFFFFFF);

        int left = panelLeft();
        int w = panelWidth();
        int textW = w - 74;
        for (int i = 0; i < results.size(); i++) {
            ModrinthApi.Project p = results.get(i);
            int y = TOP + i * ROW_H;
            context.fill(left, y, left + w, y + ROW_H - 2, 0x60000000);
            context.drawTextWithShadow(this.textRenderer,
                    Text.literal(this.textRenderer.trimToWidth(p.title(), textW)), left + 4, y + 2, 0xFFFFFFFF);
            String sub = p.author() + "  -  " + downloads(p.downloads()) + " " + tr("downloads", "загрузок");
            context.drawTextWithShadow(this.textRenderer,
                    Text.literal(this.textRenderer.trimToWidth(sub, textW)), left + 4, y + 12, 0xFF8FA0FF);
            context.drawTextWithShadow(this.textRenderer,
                    Text.literal(this.textRenderer.trimToWidth(p.description(), textW)), left + 4, y + 22, 0xFFAAAAAA);
        }

        if (!status.isEmpty()) {
            context.drawCenteredTextWithShadow(this.textRenderer,
                    Text.literal(this.textRenderer.trimToWidth(status, w)), this.width / 2, this.height - 40, 0xFFFFFF55);
        } else if (total > 0) {
            int pages = Math.max(1, (total + perPage - 1) / perPage);
            context.drawCenteredTextWithShadow(this.textRenderer,
                    Text.literal((page + 1) + " / " + pages), this.width / 2, this.height - 40, 0xFFAAAAAA);
        }

        super.render(context, mouseX, mouseY, delta);
    }

    private static String downloads(long n) {
        if (n >= 1_000_000) {
            return String.format("%.1fM", n / 1_000_000.0);
        }
        if (n >= 1_000) {
            return String.format("%.1fK", n / 1_000.0);
        }
        return Long.toString(n);
    }
}
