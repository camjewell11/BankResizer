/*
 * Copyright (c) 2026, camjewell11
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES ARE DISCLAIMED. SEE LICENSE FOR DETAIL.
 */
package com.bankresizer;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.config.Range;

@ConfigGroup(BankResizerConfig.GROUP)
public interface BankResizerConfig extends Config
{
	String GROUP = "bankresizer";

	/** Fewest rows worth showing. */
	int MIN_ROWS = 2;

	/** Most rows the setting offers; past this it is the same as off. */
	int MAX_ROWS = 20;

	@ConfigSection(
		name = "Bank still wrong when off?",
		description = "The bank goes back to normal on its own when this plugin is"
			+ " turned off."
			+ "<br><br>If it still looks wrong, with columns out of line or labels cut"
			+ " off, another plugin is arranging the bank from positions of its own"
			+ " that no longer suit the width."
			+ "<br><br>Potion Storage Customizer, Expanded Bank, Bank Tag Layouts,"
			+ " Bank Tags and Inventory Setups all place things themselves, and so"
			+ " will any other plugin that arranges what is in the bank. Turn them"
			+ " off, open the bank once, then turn them back on."
			+ "<br><br>Restarting the client does not clear it, because those"
			+ " positions are saved between sessions.",
		position = 10,
		closedByDefault = false
	)
	String RECOVERY = "recovery";

	@ConfigItem(
		keyName = "columns",
		name = "Columns",
		description = "Items per row in the bank, from 8 to 28."
			+ "<br><br>8 is the normal game layout and leaves the bank untouched."
			+ "<br><br>Takes effect the next time you open the bank."
			+ "<br><br>Capped to whatever fits in your client window, so asking for"
			+ " more than there is room for gives you as many as fit."
			+ "<br><br>Tabs with a saved bank tag layout keep their own 8 column"
			+ " arrangement unless \"Widen bank tag layouts\" is enabled below."
			+ "<br><br>Has no effect in fixed mode, which has no room to spare.",
		position = 0
	)
	@Range(
		min = BankLayout.VANILLA_COLUMNS,
		max = BankLayout.MAX_COLUMNS
	)
	default int columns()
	{
		// Defaults to the unmodified game layout so that installing the plugin
		// changes nothing until the user asks for it.
		return BankLayout.VANILLA_COLUMNS;
	}

	@ConfigItem(
		keyName = "limitRows",
		name = "Limit rows on screen",
		description = "Show only so many rows of items at a time, and scroll for"
			+ " the rest."
			+ "<br><br>The bank window stays the size it was; only the part the items"
			+ " are in gets shorter."
			+ "<br><br>Takes effect the next time you open the bank.",
		position = 2
	)
	default boolean limitRows()
	{
		return false;
	}

	@Range(
		min = MIN_ROWS,
		max = MAX_ROWS
	)
	@ConfigItem(
		keyName = "rows",
		name = "Rows on screen",
		description = "How many rows of items to show at a time, when the setting"
			+ " above is on."
			+ "<br><br>Six gives the layout the bank has in fixed mode."
			+ "<br><br>Ignored if the bank has room for fewer than this anyway.",
		position = 3
	)
	default int rows()
	{
		return 6;
	}

	@ConfigItem(
		keyName = "fitToWidth",
		name = "Fit to window width",
		description = "Use as many columns as fit in your client window,"
			+ " ignoring the column count above."
			+ "<br><br>Takes effect the next time you open the bank."
			+ "<br><br>Resizing the client returns the bank to 8 columns until you"
			+ " reopen it, when it is fitted to the new size.",
		position = 1
	)
	default boolean fitToWidth()
	{
		return false;
	}

	@ConfigItem(
		keyName = "widenBankTagLayouts",
		name = "Widen bank tag layouts",
		description = "Reflow built-in Bank Tags layouts across the widened bank"
			+ " instead of keeping them at 8 columns (excludes Inventory Setups layouts)."
			+ "<br><br>Layouts are stored as a flat order, so they reflow when"
			+ " the column count changes.",
		position = 4
	)
	default boolean widenBankTagLayouts()
	{
		return false;
	}

	@ConfigItem(
		keyName = "inventorySetupsAlignment",
		name = "Inventory Setups layout",
		description = "Where to draw 8-column Inventory Setups layouts when the"
			+ " bank is widened.",
		position = 5
	)
	default InventorySetupsAlignment inventorySetupsAlignment()
	{
		return InventorySetupsAlignment.LEFT;
	}
}
