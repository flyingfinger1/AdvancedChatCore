/*
 * Copyright (C) 2021-2022 DarkKronicle
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package io.github.darkkronicle.advancedchatcore.util;

import net.minecraft.util.FormattedCharSequence;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.ComponentRenderUtils;
import net.minecraft.network.chat.*;
import net.minecraft.ChatFormatting;
import net.minecraft.util.Unit;

/** Class to format text without losing data */
@Environment(EnvType.CLIENT)
public class StyleFormatter {

    /**
     * An interface to take multiple inputs from a string that has the Section Symbol formatting
     * combined with standard {@link Component} formatting.
     */
    public interface FormattingVisitable {
        /**
         * Accepts a character with information about current formatting
         *
         * @param c Current character
         * @param currentIndex The current index of the raw string
         * @param realIndex The current index without formatting symbols
         * @param textStyle The style that the text currently has
         * @param formattingStyle The style that combines text formatting and formatting symbols
         * @return Whether to continue
         */
        boolean accept(
                char c, int currentIndex, int realIndex, Style textStyle, Style formattingStyle);
    }

    private int currentIndex;
    private int realIndex;
    private int skipBy = 0;
    private Style currentStyle;
    private Style lastTextStyle = null;
    private final FormattingVisitable visitor;
    private final int length;

    /** Results of different parts of formatting */
    private enum Result {
        /** Go up a character */
        INCREMENT,

        /** Go to the next {@link StringVisitable} */
        SKIP,

        /** STOP */
        TERMINATE,
    }

    /**
     * Creates a StyleFormatter for a given length and a {@link FormattingVisitable}
     *
     * <p>This class is meant to be updated with a {@link StringVisitable.StyledVisitor}
     *
     * @param visitor {@link FormattingVisitable} to get updated with each visible character
     * @param length Length of the string
     */
    public StyleFormatter(FormattingVisitable visitor, int length) {
        this.visitor = visitor;
        this.currentIndex = 0;
        this.realIndex = 0;
        this.currentStyle = Style.EMPTY;
        this.length = length;
    }

    /** Sends the current character with the current information to the visitor. */
    private boolean sendToVisitor(char c, Style textStyle) {
        return visitor.accept(c, currentIndex, realIndex, textStyle, currentStyle);
    }

    /** Handles how section symbols get processed */
    private Result updateSection(Style textStyle, Character nextChar, String rest) {
        if (nextChar == null) {
            return Result.SKIP;
        }
        if (nextChar == '#') {
            if (rest.length() > 6) {
                String format = rest.substring(1, 7);
                if (!SearchUtils.isMatch(format, "^[0-9a-fA-F]{6}", FindType.REGEX)) {
                    currentIndex++;
                    return Result.INCREMENT;
                }
                int red = Integer.parseInt(format.substring(0, 2), 16);
                int green = Integer.parseInt(format.substring(2, 4), 16);
                int blue = Integer.parseInt(format.substring(4, 6), 16);
                TextColor color = TextColor.fromRgb(new Color(red, green, blue, 255).color());
                if (currentStyle.equals(Style.EMPTY) || currentStyle.equals(textStyle)) {
                    // If it's empty or different rely on just the current text style
                    // Arbitrary color
                    currentStyle = textStyle.applyLegacyFormat(ChatFormatting.BLACK);
                } else {
                    // Styles are different so we take what happened before. This allows us to chain
                    // formatting symbols.

                    // Arbitrary color to reset
                    currentStyle = currentStyle.applyLegacyFormat(ChatFormatting.BLACK);
                }
                currentStyle = currentStyle.withColor(color);
                currentIndex += 7;
                skipBy = 6;
            }
            return Result.INCREMENT;
        }
        ChatFormatting formatting = ChatFormatting.getByCode(nextChar);
        if (formatting != null) {
            if (formatting == ChatFormatting.RESET) {
                // If it resets, just go to what the current text is.
                currentStyle = textStyle;
            } else {
                if (currentStyle.equals(Style.EMPTY) || currentStyle.equals(textStyle)) {
                    // If it's empty or different rely on just the current text style
                    currentStyle = textStyle.applyLegacyFormat(formatting);
                } else {
                    // Styles are different so we take what happened before. This allows us to chain
                    // formatting symbols.
                    currentStyle = currentStyle.applyLegacyFormat(formatting);
                }
            }
            if (currentStyle.equals(Style.EMPTY)) {
                currentStyle = textStyle;
            }
        }
        currentIndex++;
        return Result.INCREMENT;
    }

    /**
     * Updates current visitable data as well as signifies whether to end.
     *
     * <p>Calling this method will result in each 'visible' character being sent to the {@link
     * FormattingVisitable}
     *
     * @param textStyle Style of the current string
     * @param string The current string
     * @return Value to terminate. Follows {@link StringVisitable.StyledVisitor} return values.
     */
    public Optional<Optional<Unit>> updateStyle(Style textStyle, String string) {
        if (lastTextStyle == null) {
            lastTextStyle = textStyle;
        }
        currentStyle = textStyle;
        int stringLength = string.length();
        for (int i = 0; i < stringLength; i++) {
            char c = string.charAt(i);
            Character nextChar = null;
            if (i + 1 < stringLength) {
                nextChar = string.charAt(i + 1);
            }
            if (c == '§') {
                skipBy = 0;
                switch (updateSection(textStyle, nextChar, string.substring(i + 1))) {
                    case SKIP:
                        return Optional.empty();
                    case TERMINATE:
                        return Optional.of(FormattedText.STOP_ITERATION);
                    case INCREMENT:
                        i++;
                }
                i += skipBy;
            } else if (sendToVisitor(c, textStyle)) {
                realIndex++;
            } else {
                return Optional.of(FormattedText.STOP_ITERATION);
            }
            currentIndex++;
        }
        lastTextStyle = textStyle;
        return Optional.empty();
    }

    /**
     * Formats text that contains styling data as well as formatting symbols
     *
     * <p>This method is used to remove section symbols while maintaining previous formatting as
     * well as new formatting.
     *
     * @param text Component to reformat
     * @return Formatted text
     */
    public static MutableComponent formatText(Component text) {
        MutableComponent t = Component.empty();
        int length = text.getString().length();
        StyleFormatter formatter =
                new StyleFormatter(
                        (c, index, formattedIndex, style, formattedStyle) -> {
                            t.append(Component.literal(String.valueOf(c)).withStyle(formattedStyle));
                            return true;
                        },
                        length);
        // 26.4: visit(StyledContentConsumer, Style) gained an initial-value param (null = none).
        text.visit(formatter::updateStyle, null, Style.EMPTY);
        return flattenText(t);
    }

    public static MutableComponent flattenText(Component text) {
        List<Component> newSiblings = new ArrayList<>();
        Style last = text.getStyle();
        StringBuilder content = new StringBuilder(TextUtil.getContent(text.getContents()));
        for (Component t : text.getSiblings()) {
            if (t.getStyle().equals(last)) {
                content.append(TextUtil.getContent(t.getContents()));
                continue;
            }
            newSiblings.add(Component.literal(content.toString()).withStyle(last));
            content = new StringBuilder(TextUtil.getContent(t.getContents()));
            last = t.getStyle();
        }
        newSiblings.add(Component.literal(content.toString()).withStyle(last));
        MutableComponent newText = Component.empty();
        for (Component sibling : newSiblings) {
            newText.append(sibling);
        }
        return newText;
    }

    /**
     * Wraps text into multiple lines
     *
     * @param textRenderer Font to handle text
     * @param scaledWidth Maximum width before the line breaks
     * @param text Component to break up
     * @return List of MutableComponent of the new lines
     */
    public static List<Component> wrapText(Font textRenderer, int scaledWidth, Component text) {
        ArrayList<Component> lines = new ArrayList<>();
        for (FormattedCharSequence breakRenderedChatMessageLine : ComponentRenderUtils.wrapComponents(text, scaledWidth, textRenderer)) {
            lines.add(new TextBuilder().append(breakRenderedChatMessageLine).build());
        }
        return lines;
    }
}
