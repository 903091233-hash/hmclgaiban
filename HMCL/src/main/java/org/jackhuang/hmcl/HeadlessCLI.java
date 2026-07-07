/*
 * Hello Minecraft! Launcher
 * Copyright (C) 2026 huangyuhui <huanghongxun2008@126.com> and contributors
 */
package org.jackhuang.hmcl;

import javafx.application.Platform;
import org.jackhuang.hmcl.auth.Account;
import org.jackhuang.hmcl.auth.AuthInfo;
import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.download.VersionList;
import org.jackhuang.hmcl.download.game.GameInstallTask;
import org.jackhuang.hmcl.download.game.GameRemoteVersion;
import org.jackhuang.hmcl.game.*;
import org.jackhuang.hmcl.java.JavaManager;
import org.jackhuang.hmcl.java.JavaRuntime;
import org.jackhuang.hmcl.setting.*;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.util.CacheRepository;
import org.jackhuang.hmcl.util.PortablePath;
import org.jackhuang.hmcl.util.platform.ManagedProcess;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Headless CLI + AI data-driven game control.
///
/// Commands:
///   --install <ver>              Install Minecraft version
///   --launch <ver>               Launch game (stdout output)
///   --ai                         AI data mode (PacketAgent + RCON)
///   --java <path>                Java executable
///   --account <name>             Account selection
///   --list-versions / --list-accounts / --help
public final class HeadlessCLI {

    private static String installVersion, launchVersion, javaPath, accountName;
    private static String quickPlayWorld;
    private static boolean aiMode, listVersions, listAccounts, showHelp;

    private static final CountDownLatch DONE = new CountDownLatch(1);
    private static final AtomicReference<Throwable> ERR = new AtomicReference<>();

    private static boolean parse(String[] args) {
        int i = 0;
        while (i < args.length) {
            switch (args[i]) {
                case "--help", "-h" -> showHelp = true;
                case "--install" -> { if (++i >= args.length) return err("Missing version"); installVersion = args[i]; }
                case "--launch"  -> { if (++i >= args.length) return err("Missing version"); launchVersion = args[i]; }
                case "--ai"      -> aiMode = true;
                case "--world"   -> { if (++i >= args.length) return err("Missing world name"); quickPlayWorld = args[i]; }
                case "--java"    -> { if (++i >= args.length) return err("Missing path"); javaPath = args[i]; }
                case "--account" -> { if (++i >= args.length) return err("Missing name"); accountName = args[i]; }
                case "--list-versions" -> listVersions = true;
                case "--list-accounts" -> listAccounts = true;
                default -> { return err("Unknown: " + args[i]); }
            }
            i++;
        }
        if (!showHelp && !listVersions && !listAccounts && installVersion == null && launchVersion == null) {
            return err("No operation. Use --help.");
        }
        return true;
    }

    private static boolean err(String m) { System.err.println(m); return false; }

    private static void help() {
        System.out.println("""
            HMCL CLI — AI Mode
              --install <ver>   Install Minecraft
              --launch <ver>    Launch game
              --ai              AI mode (PacketAgent on port 25580)
              --java <path>     Java path
              --account <name>  Account name
              --world <name>    QuickPlay world
            """);
    }

    public static void run(String[] args) {
        if (!parse(args)) { help(); System.exit(1); return; }
        if (showHelp) { help(); System.exit(0); return; }
        try { Platform.startup(() -> worker()); }
        catch (IllegalStateException e) { worker(); }
        try { DONE.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (ERR.get() != null) { LOG.error("CLI failed", ERR.get()); System.exit(1); }
        System.exit(0);
    }

    private static void worker() {
        new Thread(() -> {
            try { initAndRun(); } catch (Throwable e) { ERR.set(e); } finally { DONE.countDown(); }
        }, "HMCL-CLI").start();
    }

    private static void initAndRun() {
        try { SettingsManager.init(); } catch (Exception e) { throw new RuntimeException(e); }
        DownloadProviders.init(); ProxyManager.init(); Accounts.init();
        GameDirectoryManager.init(); AuthlibInjectorServers.init();
        CacheRepository.setInstance(HMCLCacheRepository.REPOSITORY);
        JavaManager.initialize();
        try {
            if (listAccounts)  { listAcc(); return; }
            if (listVersions)  { listVer(); return; }
            if (installVersion != null) { install(installVersion); System.out.println("---"); }
            if (launchVersion != null)  { launch(launchVersion); }
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static void listAcc() {
        for (Account a : Accounts.getAccounts())
            System.out.printf("  %s (%s)%n", a.getProfileName(), a.getClass().getSimpleName());
    }

    private static void listVer() {
        GameDirectory d = GameDirectoryManager.getSelectedGameDirectory();
        if (d == null) return;
        HMCLGameRepository r = new HMCLGameRepository(d);
        try { r.refreshVersionsAsync().run(); } catch (Exception e) { return; }
        for (Version v : r.getVersions()) System.out.printf("  %s%n", v.getId());
    }

    @SuppressWarnings("unchecked")
    private static void install(String vid) throws Exception {
        System.out.println("Installing Minecraft " + vid + "...");
        GameDirectory d = dir(); HMCLGameRepository r = new HMCLGameRepository(d);
        DefaultDependencyManager dm = r.getDependency();
        VersionList<GameRemoteVersion> vl = (VersionList<GameRemoteVersion>) dm.getVersionList("game");
        vl.refreshAsync(vid).run();
        GameRemoteVersion rv = vl.getVersions(vid).stream()
                .filter(v -> v.getSelfVersion().equals(vid)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Not found: " + vid));
        new GameInstallTask(dm, new Version(vid), rv).run();
        r.refreshVersionsAsync().run();
        System.out.println("  Installed: " + vid);
    }

    private static void launch(String vid) throws Exception {
        System.out.println("Launching " + vid + "...");
        Account acc = acc(); if (acc == null) throw new IllegalStateException("No account");
        JavaRuntime java = java(); if (java == null) throw new IllegalStateException("No java");
        GameDirectory d = dir(); HMCLGameRepository r = new HMCLGameRepository(d);
        r.refreshVersionsAsync().run();
        if (!r.hasVersion(vid)) throw new IllegalArgumentException("Not installed: " + vid);
        Version ver = r.getResolvedVersion(vid);
        r.getDependency().checkGameCompletionAsync(ver, false).run();
        AuthInfo ai; try { ai = acc.logIn(); } catch (Exception e) { ai = acc.playOffline(); }

        if (aiMode && quickPlayWorld != null) enableRcon(r.getBaseDirectory(), quickPlayWorld);

        LaunchOptions.Builder b = new LaunchOptions.Builder();
        b.setGameDir(r.getBaseDirectory()); b.setJava(java); b.setVersionName(vid);
        b.setVersionType(ver.getType().name()); b.setProfileName(acc.getProfileName());
        b.setMaxMemory(4096); b.setMinMemory(256); b.setWidth(854); b.setHeight(480);

        // Attach PacketInterceptor Agent
        if (aiMode) {
            Path agentJar = Metadata.HMCL_LOCAL_HOME.getParent().resolve(
                    "minecraft/libraries/PacketInterceptor/build/packet-interceptor.jar");
            if (Files.exists(agentJar)) {
                b.setJavaAgents(List.of(agentJar.toAbsolutePath().toString()));
                System.out.println("  Packet Agent: " + agentJar);
            }
        }
        if (quickPlayWorld != null) {
            b.setQuickPlayOption(new QuickPlayOption.SinglePlayer(quickPlayWorld));
            System.out.println("  QuickPlay → world: " + quickPlayWorld);
        }
        LaunchOptions lo = b.create();
        System.out.println("  Starting...");
        HMCLGameLauncher launcher = new HMCLGameLauncher(r, ver, ai, lo,
                new org.jackhuang.hmcl.launch.ProcessListener() {
                    @Override public void onLog(String log, boolean err) {
                        if (err) System.err.print(log); else System.out.print(log);
                    }
                    @Override public void onExit(int code, org.jackhuang.hmcl.launch.ProcessListener.ExitType t) {
                        System.out.println("\n  Game exit: " + code + " " + t);
                    }
                }, false);
        ManagedProcess proc = launcher.launch();
        if (aiMode) {
            System.out.println("\n[AI] PacketAgent active on port 25580. Game running...");
            System.out.println("[AI] Connect via Python GUI or telnet 127.0.0.1 25580");
            while (proc.isRunning()) { Thread.sleep(5000); }
        }
    }

    private static void enableRcon(Path gameDir, String worldName) throws IOException {
        Path worldDir = gameDir.resolve("saves").resolve(worldName);
        for (Path dir : new Path[]{gameDir, worldDir}) {
            if (!Files.isDirectory(dir)) continue;
            Path propsFile = dir.resolve("server.properties");
            StringBuilder sb = new StringBuilder();
            boolean hasRcon = false;
            if (Files.exists(propsFile)) {
                for (String line : Files.readAllLines(propsFile)) {
                    if (line.startsWith("enable-rcon=")) { sb.append("enable-rcon=true\n"); hasRcon = true; }
                    else if (line.startsWith("rcon.password=")) { sb.append("rcon.password=hmcl\n"); }
                    else if (line.startsWith("rcon.port=")) { sb.append("rcon.port=25575\n"); }
                    else sb.append(line).append('\n');
                }
            }
            if (!hasRcon) sb.append("enable-rcon=true\nrcon.password=hmcl\nrcon.port=25575\n");
            Files.write(propsFile, sb.toString().getBytes());
        }
        System.out.println("  RCON enabled (world=" + worldName + ")");
    }

    private static Account acc() {
        if (!"".equals(accountName)) {
            for (Account a : Accounts.getAccounts())
                if (a.getProfileName().equals(accountName)) return a;
        }
        List<Account> list = Accounts.getAccounts();
        return list.isEmpty() ? null : list.get(0);
    }

    private static JavaRuntime java() throws Exception {
        if (javaPath != null) {
            Path jp = Paths.get(javaPath);
            if (Files.isExecutable(jp)) {
                JavaRuntime rt = JavaManager.getJava(jp);
                if (rt != null) return rt;
            }
        }
        // Fallback: use the first compatible Java from the repository
        for (JavaRuntime rt : JavaManager.getAllJava()) {
            if (JavaManager.isCompatible(rt.getPlatform())) {
                return rt;
            }
        }
        // Last resort: JDK 17
        Path jdk17 = Paths.get("D:\\Java\\jdk-17\\bin\\java.exe");
        if (Files.isExecutable(jdk17)) return JavaManager.getJava(jdk17);
        return null;
    }

    private static GameDirectory dir() {
        GameDirectory gd = GameDirectoryManager.getSelectedGameDirectory();
        if (gd != null) return gd;
        // Create default with proper constructor
        GameDirectory defaultGd = new GameDirectory(
            GameDirectoryManager.newGameDirectoryId(),
            null,
            PortablePath.of(".minecraft"));
        GameDirectoryManager.setSelectedGameDirectory(defaultGd);
        return defaultGd;
    }
}
