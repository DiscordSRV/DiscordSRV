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

package github.scarsz.discordsrv.util;

import github.scarsz.discordsrv.DiscordSRV;
import net.kyori.adventure.platform.bukkit.MinecraftComponentSerializer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.TranslationArgument;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.command.CommandSender;

import java.lang.reflect.Method;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;

/**
 * Sends our relocated {@link Component}s through the adventure API that is built into Paper.
 * <p>
 * This is only used when adventure-platform doesn't support the server's Minecraft version (1.21.6 and above):
 * it then falls back to legacy text, which loses hover and click events.
 */
final class PaperMessageUtil {

    private static final Object NATIVE_GSON_SERIALIZER;
    private static final Method NATIVE_DESERIALIZE;
    private static final Method NATIVE_SEND_MESSAGE;

    static {
        Object serializer = null;
        Method deserialize = null;
        Method sendMessage = null;
        try {
            // workaround for us having a relocated version of adventure
            // methods are grabbed from interfaces due to implementations being inaccessible
            Class<?> gsonClass = Class.forName("net.ky".concat("ori.adventure.text.serializer.gson.GsonComponentSerializer"));
            Class<?> componentClass = Class.forName("net.ky".concat("ori.adventure.text.Component"));

            sendMessage = CommandSender.class.getMethod("sendMessage", componentClass);
            deserialize = gsonClass.getMethod("deserialize", Object.class);
            serializer = gsonClass.getMethod("gson").invoke(null);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // not Paper, or a version of it without adventure
        }

        NATIVE_GSON_SERIALIZER = serializer;
        NATIVE_DESERIALIZE = deserialize;
        NATIVE_SEND_MESSAGE = sendMessage;
    }

    private PaperMessageUtil() {}

    /**
     * Whether messages should be sent using this class instead of adventure-platform.
     */
    static boolean isNeeded() {
        return NATIVE_GSON_SERIALIZER != null && !MinecraftComponentSerializer.isSupported();
    }

    /**
     * Converts the given {@link Component} to the server's own component type.
     *
     * @param component the component to convert
     * @return the converted component for {@link #sendMessage(CommandSender, Object)},
     * or {@code null} if it could not be converted
     */
    static Object toNative(Component component) {
        try {
            String json = GsonComponentSerializer.gson().serialize(removeInvalidClickEvents(component));
            return NATIVE_DESERIALIZE.invoke(NATIVE_GSON_SERIALIZER, json);
        } catch (ReflectiveOperationException | RuntimeException e) {
            DiscordSRV.debug(e);
            return null;
        }
    }

    /**
     * Sends a component from {@link #toNative(Component)}.
     *
     * @param commandSender the command sender to send the component to
     * @param nativeComponent the converted component, may be {@code null}
     * @return {@code false} if the message was not sent, and should be sent through adventure-platform instead
     */
    static boolean sendMessage(CommandSender commandSender, Object nativeComponent) {
        if (nativeComponent == null) return false;

        try {
            NATIVE_SEND_MESSAGE.invoke(commandSender, nativeComponent);
            return true;
        } catch (ReflectiveOperationException e) {
            DiscordSRV.debug(e);
            return false;
        }
    }

    /**
     * Removes click events that Minecraft 1.21.5 and above rejects.
     * Older versions only ignore the click, but newer ones fail to process the entire message.
     */
    static Component removeInvalidClickEvents(Component component) {
        ClickEvent clickEvent = component.clickEvent();
        if (clickEvent != null && !isValid(clickEvent)) {
            component = component.clickEvent(null);
        }

        HoverEvent<?> hoverEvent = component.hoverEvent();
        if (hoverEvent != null && hoverEvent.value() instanceof Component) {
            component = component.hoverEvent(HoverEvent.showText(removeInvalidClickEvents((Component) hoverEvent.value())));
        }

        if (component instanceof TranslatableComponent) {
            TranslatableComponent translatable = (TranslatableComponent) component;
            List<TranslationArgument> arguments = new ArrayList<>();
            for (TranslationArgument argument : translatable.arguments()) {
                arguments.add(argument.value() instanceof Component
                        ? TranslationArgument.component(removeInvalidClickEvents((Component) argument.value()))
                        : argument);
            }
            component = translatable.arguments(arguments);
        }

        List<Component> children = new ArrayList<>();
        for (Component child : component.children()) {
            children.add(removeInvalidClickEvents(child));
        }
        return component.children(children);
    }

    private static boolean isValid(ClickEvent clickEvent) {
        ClickEvent.Payload payload = clickEvent.payload();
        String value = payload instanceof ClickEvent.Payload.Text ? ((ClickEvent.Payload.Text) payload).value() : null;

        switch (clickEvent.action()) {
            case OPEN_URL:
                return isWebUrl(value);
            case RUN_COMMAND:
            case SUGGEST_COMMAND:
                // same as the characters allowed in chat
                return value != null && value.chars().allMatch(c -> c != '§' && c >= ' ' && c != '\u007F');
            case CHANGE_PAGE:
                return payload instanceof ClickEvent.Payload.Int && ((ClickEvent.Payload.Int) payload).integer() > 0;
            case OPEN_FILE:
                return false;
            default:
                return true;
        }
    }

    private static boolean isWebUrl(String url) {
        if (url == null) return false;

        try {
            String scheme = new URI(url).getScheme();
            return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
        } catch (URISyntaxException e) {
            return false;
        }
    }

}
