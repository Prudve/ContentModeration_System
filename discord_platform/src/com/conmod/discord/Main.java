package com.conmod.discord;

import com.conmod.discord.messaging.DiscordPlatform;
import com.conmod.discord.moderation.CompositeModerationService;
import com.conmod.discord.moderation.LocalRuleEngineFallback;
import com.conmod.discord.moderation.PythonPipelineClient;
import com.conmod.discord.server.DiscordHttpServer;
import com.conmod.discord.service.EventBroadcaster;
import com.conmod.discord.service.GuildManager;
import com.conmod.discord.service.MessageService;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Entry point for the ConMod Discord Messaging Platform.
 */
public class Main {
    private static final int DEFAULT_PORT = 8080;

    public static void main(String[] args) {
        int port = DEFAULT_PORT;
        if (args.length > 0) {
            try {
                port = Integer.parseInt(args[0]);
            } catch (NumberFormatException ignored) {}
        }

        printBanner(port);

        // Resolve web root directory and upload storage
        Path currentDir = Paths.get("").toAbsolutePath();
        Path webDir = currentDir.resolve("discord_platform").resolve("web");
        Path uploadDir = currentDir.resolve("discord_platform").resolve("uploads");
        Path dataDir = currentDir.resolve("discord_platform").resolve("data");

        // If running directly inside discord_platform/ directory
        if (!webDir.toFile().exists() && currentDir.resolve("web").toFile().exists()) {
            webDir = currentDir.resolve("web");
            uploadDir = currentDir.resolve("uploads");
            dataDir = currentDir.resolve("data");
        }

        // Initialize OOP Components
        GuildManager guildManager = new GuildManager();
        EventBroadcaster eventBroadcaster = new EventBroadcaster();

        PythonPipelineClient pythonClient = new PythonPipelineClient("http://127.0.0.1:8000", uploadDir);
        LocalRuleEngineFallback fallbackEngine = new LocalRuleEngineFallback();
        CompositeModerationService moderationService = new CompositeModerationService(pythonClient, fallbackEngine);

        MessageService messageService = new MessageService(guildManager, moderationService, eventBroadcaster);

        DiscordHttpServer server = new DiscordHttpServer(
            port, 
            guildManager, 
            messageService, 
            eventBroadcaster, 
            webDir, 
            uploadDir
        );

        // [Krishna] Discord features: sign-in, message statuses, reports, appeals, staff decisions.
        boolean authOn = DiscordPlatform.authEnabledFromSystemProperty();
        DiscordPlatform platform = new DiscordPlatform(guildManager, messageService, eventBroadcaster,
                dataDir, uploadDir, authOn);
        server.setDiscordPlatform(platform);
        System.out.println(authOn
                ? " Sign-in:               required (login at http://localhost:" + port + "/login.html)"
                : " Sign-in:               DISABLED (legacy mode, -Dconmod.auth=off)");

        try {
            server.start();

            // Add shutdown hook
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println("\nShutting down Discord Messaging Platform...");
                server.stop();
            }));

        } catch (Exception e) {
            System.err.println("Failed to start Discord Messaging Platform: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private static void printBanner(int port) {
        System.out.println("  ____            __  __           _   ____  _                              _ ");
        System.out.println(" / ___|___  _ __ |  \\/  | ___   __| | |  _ \\(_)___  ___ ___  _ __ __ _     | |");
        System.out.println("| |   / _ \\| '_ \\| |\\/| |/ _ \\ / _` | | | | | / __|/ __/ _ \\| '__/ _` | _  | |");
        System.out.println("| |__| (_) | | | | |  | | (_) | (_| | | |_| | \\__ \\ (_| (_) | | | (_| | || | |");
        System.out.println(" \\____\\___/|_| |_|_|  |_|\\___/ \\__,_| |____/|_|___/\\___\\___/|_|  \\__,_| \\__/|_|");
        System.out.println("================================================================================");
        System.out.println(" ConMod Multi-Tier Real-Time Content Moderation Platform");
        System.out.println(" Powered by Java Object-Oriented Architecture (Java 24)");
        System.out.println("--------------------------------------------------------------------------------");
        System.out.println(" Active Decision Thresholds:");
        System.out.println("   - Toxic:         Accept < 0.50 | Review [0.50, 0.99)  | Reject >= 0.990");
        System.out.println("   - Threat:        Accept < 0.50 | Review [0.50, 0.950) | Reject >= 0.950");
        System.out.println("   - Insult:        Accept < 0.50 | Review [0.50, 0.944) | Reject >= 0.944");
        System.out.println("   - Identity hate: Accept < 0.50 | Review [0.50, 0.950) | Reject >= 0.950");
        System.out.println("   - Image Policy:  V3 classifier + OCR + review fallback");
        System.out.println(" Python Model Endpoint: http://127.0.0.1:8000/api/moderate/{text,image}");
        System.out.println(" Server URL:            http://localhost:" + port);
        System.out.println("================================================================================");
    }
}
