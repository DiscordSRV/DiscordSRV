/*
 * DiscordSRV - https://github.com/DiscordSRV/DiscordSRV
 *
 * Copyright (C) 2016 - 2024 Austin "Scarsz" Shapiro
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-3.0.html>.
 */

package github.scarsz.discordsrv.modules.alerts;

import alexh.weak.Dynamic;
import alexh.weak.Weak;
import github.scarsz.discordsrv.Debug;
import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.api.Subscribe;
import github.scarsz.discordsrv.objects.ExpiringDualHashBidiMap;
import github.scarsz.discordsrv.objects.Lag;
import github.scarsz.discordsrv.objects.MessageFormat;
import github.scarsz.discordsrv.util.*;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.TextChannel;
import net.dv8tion.jda.api.events.GenericEvent;
import net.dv8tion.jda.api.hooks.EventListener;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.plugin.RegisteredListener;
import org.jetbrains.annotations.NotNull;
import org.springframework.expression.ParseException;
import org.springframework.expression.spel.SpelEvaluationException;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class AlertListener implements Listener, EventListener {

    private static final Pattern VALID_CLASS_NAME_PATTERN = Pattern.compile("([\\p{L}_$][\\p{L}\\p{N}_$]*\\.)*[\\p{L}_$][\\p{L}\\p{N}_$]*");
    private static final List<String> BLACKLISTED_CLASS_NAMES = Arrays.asList(
            // Causes issues with logins with some plugins
            "com.destroystokyo.paper.event.player.PlayerHandshakeEvent",
            // Causes server to on to the main thread & breaks team color on Paper
            "org.bukkit.event.player.PlayerChatEvent",
            // We explicitly listen to these events
            "org.bukkit.event.player.PlayerCommandPreprocessEvent",
            "org.bukkit.event.server.ServerCommandEvent"
    );
    private static final List<String> SYNC_EVENT_NAMES = Arrays.asList(
            // Needs to be sync because block data will be stale by time async task runs
            "org.bukkit.event.block.BlockBreakEvent"
    );

    private static final List<Class<?>> BLACKLISTED_CLASSES = new ArrayList<>();

    private final Map<String, String> validClassNameCache = new ExpiringDualHashBidiMap<>(TimeUnit.MINUTES.toMillis(1));
    private final Set<String> activeTriggers = new HashSet<>();
    private boolean anyCommandTrigger = false;

    static {
        for (String className : BLACKLISTED_CLASS_NAMES) {
            try {
                BLACKLISTED_CLASSES.add(Class.forName(className));
            } catch (ClassNotFoundException ignored) {}
        }
    }

    private final RegisteredListener listener;
    private final List<Dynamic> alerts = new ArrayList<>();
    private boolean registered = false;

    public AlertListener() {
        listener = new RegisteredListener(
                new Listener() {
                    @Override
                    public String toString() {
                        return "DiscordSRV Alerts";
                    }
                },
                (listener, event) -> runAlertsForEvent(event),
                EventPriority.MONITOR,
                DiscordSRV.getPlugin(),
                false
        );
        reloadAlerts();
    }

    public void hackIntoAllHandlerLists() {
        //
        // Bukkit's API has no easy way to listen for all events
        // The best thing you can do is add a listener to all the HandlerList's
        // (and ignore some problematic events)
        //
        // Thus, we have to resort to making a proxy HandlerList.allLists list that adds our listener whenever a new
        // handler list is created by an event being initialized
        //
        try {
            Field allListsField = HandlerList.class.getDeclaredField("allLists");
            allListsField.setAccessible(true);

            if (Modifier.isFinal(allListsField.getModifiers())) {
                try {
                    Field modifiersField = Field.class.getDeclaredField("modifiers");
                    modifiersField.setAccessible(true);
                    modifiersField.setInt(allListsField, allListsField.getModifiers() & ~Modifier.FINAL);
                } catch (NoSuchFieldException ignored) {
                    // No can do
                }
            }

            // set the HandlerList.allLists field to be a proxy list that adds our listener to all initializing lists
            allListsField.set(null, new ArrayList<HandlerList>() {
                {
                    // add any already existing handler lists to our new proxy list
                    synchronized (this) {
                        this.addAll(HandlerList.getHandlerLists());
                    }
                }

                @Override
                public boolean addAll(Collection<? extends HandlerList> c) {
                    boolean changed = false;
                    for (HandlerList handlerList : c) {
                        if (add(handlerList)) changed = true;
                    }
                    return changed;
                }

                @Override
                public boolean add(HandlerList list) {
                    boolean added = super.add(list);
                    addListener(list);
                    return added;
                }
            });
        } catch (NoSuchFieldException | IllegalAccessException e) {
            DiscordSRV.error(e);
        }
    }

    private void addListener(HandlerList handlerList) {
        for (Class<?> blacklistedClass : BLACKLISTED_CLASSES) {
            try {
                HandlerList list = (HandlerList) blacklistedClass.getMethod("getHandlerList").invoke(null);
                if (handlerList == list) {
                    DiscordSRV.debug(Debug.ALERTS, "Skipping registering HandlerList for " + blacklistedClass.getName() + " for alerts");
                    return;
                }
            } catch (NoSuchMethodException | InvocationTargetException | IllegalAccessException e) {
                DiscordSRV.debug(Debug.ALERTS, "Failed to check if HandlerList was for " + blacklistedClass.getName() + ": " + e.toString());
            }
        }
        for (StackTraceElement stackTraceElement : Thread.currentThread().getStackTrace()) {
            String match = BLACKLISTED_CLASS_NAMES.stream().filter(className -> stackTraceElement.getClassName().equals(className)).findAny().orElse(null);
            if (match != null && stackTraceElement.getMethodName().equals("<clinit>")) {
                DiscordSRV.debug(Debug.ALERTS, "Skipping registering HandlerList for " + match + " for alerts (during event init)");
                return;
            }
        }
        if (Arrays.stream(handlerList.getRegisteredListeners()).noneMatch(listener::equals)) handlerList.register(listener);
    }

    public void reloadAlerts() {
        validClassNameCache.clear();
        activeTriggers.clear();
        anyCommandTrigger = false;
        alerts.clear();
        Optional<List<Map<?, ?>>> optionalAlerts = DiscordSRV.config().getOptional("Alerts");
        if (registered) unregister();

        if (!optionalAlerts.isPresent() || optionalAlerts.get().isEmpty()) {
            return;
        }

        List<String> simpleClassNames = new ArrayList<>();
        Set<HandlerList> handlerLists = new HashSet<>();
        long count = optionalAlerts.get().size();

        for (Map<?, ?> map : optionalAlerts.get()) {
            Dynamic alert = Dynamic.from(map);
            alerts.add(alert);
            Set<String> triggers = getTriggers(alert);

            for (String trigger : triggers) {
                if (trigger.startsWith("/")) {
                    anyCommandTrigger = true;
                    continue;
                }
                activeTriggers.add(trigger.toLowerCase(Locale.ROOT));

                if (!trigger.contains(".")) {
                    simpleClassNames.add(trigger);
                    continue;
                }

                try {
                    Class<?> eventClass = Class.forName(getEventClassName(trigger));
                    if (!Event.class.isAssignableFrom(eventClass)) {
                        // Not a Bukkit event ignore (DiscordSRV & JDA events don't need to be registered explicitly)
                        continue;
                    }
                    if (PlayerCommandPreprocessEvent.class.isAssignableFrom(eventClass)
                            || ServerCommandEvent.class.isAssignableFrom(eventClass)) {
                        // Already registered, don't register again
                        continue;
                    }

                    Method method = null;
                    Class<?> handlerListClass = eventClass;
                    while (method == null && handlerListClass != null) {
                        try {
                            method = handlerListClass.getDeclaredMethod("getHandlerList");
                        } catch (NoSuchMethodException ignored) {}
                        handlerListClass = handlerListClass.getSuperclass();
                    }

                    if (method == null) {
                        DiscordSRV.error("Could not find getHandlerList method for " + eventClass.getName());
                        continue;
                    }

                    Object handlerList = method.invoke(null);
                    if (!(handlerList instanceof HandlerList)) {
                        DiscordSRV.error("Could not get HandlerList for " + eventClass.getName() + ": getHandlerList does not actually return a " + HandlerList.class.getName());
                        continue;
                    }

                    if (!handlerLists.add((HandlerList) handlerList)) {
                        // Ignore duplicate HandlerLists
                        continue;
                    }

                    addListener((HandlerList) handlerList);
                } catch (ClassNotFoundException ignored) {
                    DiscordSRV.warning("Could not find event for alert trigger: " + trigger);
                } catch (InvocationTargetException | IllegalAccessException e) {
                    DiscordSRV.error("Could not get HandlerList for event " + trigger, e);
                }
            }
        }

        if (!simpleClassNames.isEmpty()) {
            DiscordSRV.warning("Some alerts are using simple class names as triggers (instead of fully-classified class names including the package name), server performance may be effected.");
            DiscordSRV.warning("Support for simple class names will be removed in a future release of DiscordSRV");
            DiscordSRV.warning("The following triggers are causing this notification: " + String.join(", ", simpleClassNames));
            DiscordSRV.warning("Read https://docs.discordsrv.com/alerts/migration for more information");
            hackIntoAllHandlerLists();
        }
        registered = true;
        DiscordSRV.info(optionalAlerts.get().size() + " alert" + (count > 1 ? "s" : "") + " registered");
    }

    public List<Dynamic> getAlerts() {
        return alerts;
    }

    public void unregister() {
        HandlerList.unregisterAll(listener.getListener());
        registered = false;
    }

    @Override
    public void onEvent(@NotNull GenericEvent event) {
        runAlertsForEvent(event);
    }

    @Subscribe
    public void onDSRVEvent(github.scarsz.discordsrv.api.events.Event event) {
        runAlertsForEvent(event);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerCommandPreprocess(PlayerCommandPreprocessEvent event) {
        runAlertsForEvent(event);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServerCommand(ServerCommandEvent event) {
        runAlertsForEvent(event);
    }

    private void runAlertsForEvent(Object event) {
        boolean isCommand = event instanceof PlayerCommandPreprocessEvent || event instanceof ServerCommandEvent;

        String eventClassName = getEventClassName(event);
        boolean active = (isCommand && anyCommandTrigger)
                || activeTriggers.contains(eventClassName.toLowerCase(Locale.ROOT))
                || activeTriggers.contains(getEventName(event).toLowerCase(Locale.ROOT));
        if (!active) {
            if (event instanceof Event) {
                // remove us from HandlerLists that we don't need (we can do this here, since we have the full class name)
                // but we need to ignore events where the HandlerList may be inherited from a super class
                Class<?> checkClass = event.getClass().getSuperclass();

                boolean anySuperClassHasHandlersMethod = false;
                while (checkClass != null) {
                    try {
                        checkClass.getDeclaredMethod("getHandlers");
                        anySuperClassHasHandlersMethod = true;
                        break;
                    } catch (NoSuchMethodException ignored) {}

                    checkClass = checkClass.getSuperclass();
                }

                if (!anySuperClassHasHandlersMethod) {
                    HandlerList handlerList = ((Event) event).getHandlers();
                    handlerList.unregister(this);
                }
            }
            return;
        }

        String eventName = getEventName(event);
        String command = getCommand(event);
        String commandBase = getCommandBase(command);

        for (int i = 0; i < alerts.size(); i++) {
            Dynamic alert = alerts.get(i);
            Set<String> triggers = getTriggers(alert);
            triggers.removeIf(trigger -> !matchesTrigger(trigger, eventClassName, eventName, commandBase));
            if (triggers.isEmpty()) continue;

            boolean async = true;

            Dynamic asyncDynamic = alert.get("Async");
            if (asyncDynamic.isPresent()) {
                if (asyncDynamic.convert().intoString().equalsIgnoreCase("false")
                        || asyncDynamic.convert().intoString().equalsIgnoreCase("no")) {
                    async = false;
                }
            }

            for (String syncName : SYNC_EVENT_NAMES) {
                if (eventClassName.equals(syncName)) {
                    async = false;
                    break;
                }
            }

            if (async) {
                int alertIndex = i;
                SchedulerUtil.runTaskAsynchronously(DiscordSRV.getPlugin(), () -> process(event, eventName, command, alert, triggers, alertIndex));
            } else {
                process(event, eventName, command, alert, triggers, i);
            }
        }
    }

    /**
     * @param commandBase the lowercase name of the command that was run, or null if the event isn't for a command
     */
    static boolean matchesTrigger(String trigger, String eventClassName, String eventName, String commandBase) {
        if (trigger == null) return false;
        if (trigger.startsWith("/")) return trigger.substring(1).equals(commandBase);
        return eventClassName.equals(trigger) || eventName.equalsIgnoreCase(trigger);
    }

    /**
     * @return the command with no leading slash or "plugin:" prefix, or null if the event isn't for a command
     */
    private String getCommand(Object event) {
        if (event instanceof PlayerCommandPreprocessEvent) {
            return stripCommandNamespace(StringUtils.substring(((PlayerCommandPreprocessEvent) event).getMessage(), 1));
        } else if (event instanceof ServerCommandEvent) {
            return stripCommandNamespace(((ServerCommandEvent) event).getCommand());
        }
        return null;
    }

    /**
     * Transforms "discordsrv:discord help" to just "discord help" for example
     */
    static String stripCommandNamespace(String command) {
        String[] split = command.split(" ", 2);
        String commandBase = split[0].substring(split[0].lastIndexOf(":") + 1);
        return commandBase + (split.length == 2 ? " " + split[1] : "");
    }

    static String getCommandBase(String command) {
        return StringUtils.isNotBlank(command) ? command.toLowerCase(Locale.ROOT).split("\\s+", 2)[0] : null;
    }

    private Set<String> getTriggers(Dynamic alert) {
        Set<String> triggers = new HashSet<>();
        Dynamic triggerDynamic = alert.get("Trigger");
        if (triggerDynamic.isList()) {
            triggers.addAll(triggerDynamic.children()
                    .map(Weak::asString)
                    .collect(Collectors.toSet())
            );
        } else if (triggerDynamic.isString()) {
            triggers.add(triggerDynamic.asString());
        }

        Set<String> finalTriggers = new HashSet<>();
        for (String trigger : triggers) {
            if (!trigger.startsWith("/")) {
                String className = validClassNameCache.get(trigger);
                if (className == null) {
                    // event trigger, make sure it's a valid class name
                    Matcher matcher = VALID_CLASS_NAME_PATTERN.matcher(trigger);
                    if (matcher.find()) {
                        // valid class name found
                        className = matcher.group();
                    }
                    validClassNameCache.put(trigger, className);
                }
                finalTriggers.add(className);
                continue;
            }
            finalTriggers.add(trigger);
        }
        return finalTriggers;
    }

    private String getEventClassName(Object event) {
        String className = event instanceof String ? (String) event : event.getClass().getName();
        return className.replace("github.scarsz.discordsrv.dependencies.jda", "net.".concat("dv8tion.jda"));
    }

    private String getEventName(Object event) {
        return event instanceof Event ? ((Event) event).getEventName() : event.getClass().getSimpleName();
    }

    static List<String> getAlertCommands(Dynamic alert) {
        if (alert == null) return Collections.emptyList();

        Dynamic commandsDynamic = alert.get("Commands");
        if (commandsDynamic == null || !commandsDynamic.isPresent()) return Collections.emptyList();

        List<String> commands = new ArrayList<>();
        if (commandsDynamic.isList()) {
            commandsDynamic.children()
                    .map(Weak::asString)
                    .filter(StringUtils::isNotBlank)
                    .forEach(commands::add);
        } else if (commandsDynamic.isString()) {
            String command = commandsDynamic.asString();
            if (StringUtils.isNotBlank(command)) commands.add(command);
        }
        return commands;
    }

    private static String formatAlertText(String content, boolean needsEscape, Object event, CommandSender sender, Player player, String command, List<String> args, TextChannel textChannel) {
        if (content == null) return null;

        // evaluate any SpEL expressions
        Map<String, Object> variables = new HashMap<>();
        variables.put("event", event);
        variables.put("server", Bukkit.getServer());
        variables.put("discordsrv", DiscordSRV.getPlugin());
        variables.put("player", player);
        variables.put("sender", sender);
        variables.put("command", command);
        variables.put("args", args);
        variables.put("allArgs", String.join(" ", args));
        variables.put("channel", textChannel);
        variables.put("jda", DiscordUtil.getJda());
        content = NamedValueFormatter.formatExpressions(content, event, variables);

        // replace any normal placeholders
        content = NamedValueFormatter.format(content, key -> {
            switch (key) {
                case "tps":
                    return Lag.getTPSString();
                case "time":
                case "date":
                    return TimeUtil.timeStamp();
                case "ping":
                    return player != null ? PlayerUtil.getPing(player) : "-1";
                case "name":
                case "username":
                    return player != null ? player.getName() : "";
                case "displayname":
                    return player != null ? MessageUtil.strip(needsEscape ? DiscordUtil.escapeMarkdown(player.getDisplayName()) : player.getDisplayName()) : "";
                case "world":
                    return player != null ? player.getWorld().getName() : "";
                case "embedavatarurl":
                    return player != null ? DiscordSRV.getAvatarUrl(player) : DiscordUtil.getJda().getSelfUser().getEffectiveAvatarUrl();
                case "botavatarurl":
                    return DiscordUtil.getJda().getSelfUser().getEffectiveAvatarUrl();
                case "botname":
                    return DiscordSRV.getPlugin().getMainGuild() != null ? DiscordSRV.getPlugin().getMainGuild().getSelfMember().getEffectiveName() : DiscordUtil.getJda().getSelfUser().getName();
                default:
                    return "{" + key + "}";
            }
        });

        return content;
    }

    private static String formatAlertCommand(String content, Object event, CommandSender sender, Player player, String command, List<String> args, TextChannel textChannel) {
        content = formatAlertText(content, false, event, sender, player, command, args, textChannel);
        if (content == null) return null;
        return PlaceholderUtil.replacePlaceholders(content, player);
    }

    /**
     * @param triggers the triggers of the alert that match the event
     */
    private void process(Object event, String eventName, String command, Dynamic alert, Set<String> triggers, int alertIndex) {
        Player player = event instanceof PlayerEvent ? ((PlayerEvent) event).getPlayer() : null;
        if (player == null) {
            // some things that do deal with players are not properly marked as a player event
            // this will check to see if a #getPlayer() method exists on events coming through
            try {
                Method getPlayerMethod = event.getClass().getMethod("getPlayer");
                if (getPlayerMethod.getReturnType().equals(Player.class)) {
                    player = (Player) getPlayerMethod.invoke(event);
                }
            } catch (Exception ignored) {
                // we tried ¯\_(ツ)_/¯
            }
        }

        CommandSender sender = null;
        if (event instanceof PlayerCommandPreprocessEvent) {
            sender = player;
        } else if (event instanceof ServerCommandEvent) {
            sender = ((ServerCommandEvent) event).getSender();
        }

        List<String> args = new LinkedList<>();
        if (StringUtils.isNotBlank(command)) {
            String[] split = command.split(" ", 2);
            if (split.length == 2) args.addAll(Arrays.asList(split[1].split(" ")));
        }

        List<String> commands = getAlertCommands(alert);
        boolean commandsDispatched = false;

        for (String trigger : triggers) {
            // make sure alert should run even if event is cancelled
            if (event instanceof Cancellable && ((Cancellable) event).isCancelled()) {
                Dynamic ignoreCancelledDynamic = alert.get("IgnoreCancelled");
                boolean ignoreCancelled = ignoreCancelledDynamic.isPresent() ? ignoreCancelledDynamic.as(Boolean.class) : true;
                if (ignoreCancelled) {
                    DiscordSRV.debug(Debug.ALERTS, "Not running alert for event " + eventName + ": event was cancelled");
                    return;
                }
            }

            Dynamic textChannelsDynamic = alert.get("Channel");
            if (textChannelsDynamic == null) {
                DiscordSRV.debug(Debug.ALERTS, "Not running alert for trigger " + trigger + ": no target channel was defined");
                return;
            }
            Set<String> channels = new HashSet<>();
            if (textChannelsDynamic.isList()) {
                textChannelsDynamic.children()
                        .map(Weak::asString)
                        .filter(Objects::nonNull)
                        .forEach(channels::add);
            } else if (textChannelsDynamic.isString()) {
                channels.add(textChannelsDynamic.asString());
            }
            Function<Function<String, Collection<TextChannel>>, Set<TextChannel>> channelResolver = converter -> {
                Set<TextChannel> textChannels = new HashSet<>();
                channels.forEach(channel -> textChannels.addAll(converter.apply(channel)));
                textChannels.removeIf(Objects::isNull);
                return textChannels;
            };

            Set<TextChannel> textChannels = channelResolver.apply(s -> {
                TextChannel target = DiscordSRV.getPlugin().getDestinationTextChannelForGameChannelName(s);
                return Collections.singleton(target);
            });
            if (textChannels.isEmpty()) {
                textChannels.addAll(channelResolver.apply(s ->
                        DiscordUtil.getJda().getTextChannelsByName(s, false)
                ));
            }
            if (textChannels.isEmpty()) {
                textChannels.addAll(channelResolver.apply(s -> NumberUtils.isDigits(s) ?
                        Collections.singleton(DiscordUtil.getJda().getTextChannelById(s)) : Collections.emptyList()));
            }

            if (textChannels.size() == 0) {
                DiscordSRV.debug(Debug.ALERTS, "Not running alert for trigger " + trigger + ": no target channel was defined/found (channels: " + channels + ")");
                return;
            }

            MessageFormat messageFormat = DiscordSRV.getPlugin().getMessageFromConfiguration("Alerts." + alertIndex);
            for (TextChannel textChannel : textChannels) {
                // check alert conditions
                boolean allConditionsMet = true;
                Dynamic conditionsDynamic = alert.dget("Conditions");
                if (conditionsDynamic.isPresent()) {
                    Iterator<Dynamic> conditions = conditionsDynamic.children().iterator();
                    while (conditions.hasNext()) {
                        Dynamic dynamic = conditions.next();
                        String expression = dynamic.convert().intoString();
                        try {
                            Boolean value = new SpELExpressionBuilder(expression)
                                    .withPluginVariables()
                                    .withVariable("event", event)
                                    .withVariable("server", Bukkit.getServer())
                                    .withVariable("discordsrv", DiscordSRV.getPlugin())
                                    .withVariable("player", player)
                                    .withVariable("sender", sender)
                                    .withVariable("command", command)
                                    .withVariable("args", args)
                                    .withVariable("allArgs", String.join(" ", args))
                                    .withVariable("channel", textChannel)
                                    .withVariable("jda", DiscordUtil.getJda())
                                    .evaluate(event, Boolean.class);
                            DiscordSRV.debug(Debug.ALERTS, "Condition \"" + expression + "\" -> " + value);
                            if (value != null && !value) {
                                allConditionsMet = false;
                                break;
                            }
                        } catch (ParseException e) {
                            DiscordSRV.error("Error while parsing expression \"" + expression + "\" for trigger \"" + trigger + "\" -> " + e.getMessage());
                        } catch (SpelEvaluationException e) {
                            DiscordSRV.error("Error while evaluating expression \"" + expression + "\" for trigger \"" + trigger + "\" -> " + e.getMessage());
                        }
                    }
                    if (!allConditionsMet) continue;
                }

                CommandSender finalSender = sender;

                Player finalPlayer = player;

                if (!commandsDispatched && !commands.isEmpty()) {
                    commandsDispatched = true;
                    for (String commandTemplate : commands) {
                        String formattedCommand = formatAlertCommand(commandTemplate, event, finalSender, finalPlayer, command, args, textChannel);
                        if (StringUtils.isBlank(formattedCommand)) continue;
                        final String commandToDispatch = formattedCommand;
                        DiscordSRV.debug(Debug.ALERTS, "Dispatching alert command \"" + commandToDispatch + "\" for trigger \"" + trigger + "\"");
                        SchedulerUtil.runTask(DiscordSRV.getPlugin(), () -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), commandToDispatch));
                    }
                }

                BiFunction<String, Boolean, String> translator = (content, needsEscape) -> {
                    content = formatAlertText(content, needsEscape, event, finalSender, finalPlayer, command, args, textChannel);
                    if (content == null) return null;
                    content = DiscordUtil.translateEmotes(content, textChannel.getGuild());
                    content = PlaceholderUtil.replacePlaceholdersToDiscord(content, finalPlayer);
                    return content;
                };

                Message message = DiscordSRV.translateMessage(messageFormat, translator);
                if (message == null) {
                    DiscordSRV.debug(Debug.ALERTS, "Not sending alert because it is configured to have no message content");
                    return;
                }

                if (messageFormat.isUseWebhooks()) {
                    WebhookUtil.deliverMessage(textChannel,
                            translator.apply(messageFormat.getWebhookName(), false),
                            translator.apply(messageFormat.getWebhookAvatarUrl(), false),
                            message.getContentRaw(), message.getEmbeds().stream().findFirst().orElse(null));
                } else {
                    DiscordUtil.queueMessage(textChannel, message);
                }
            }
        }
    }

}
