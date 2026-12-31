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

import com.google.inject.Provides;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Point;
import net.runelite.api.ScriptID;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.ScriptPostFired;
import net.runelite.api.events.WidgetClosed;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetPositionMode;
import net.runelite.api.widgets.WidgetSizeMode;
import net.runelite.api.widgets.WidgetType;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDependency;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.plugins.banktags.BankTagsPlugin;
import net.runelite.client.plugins.banktags.BankTagsService;

@Slf4j
@PluginDescriptor(
	name = "Bank Resizer",
	description = "Widen the bank interface to show more columns of items",
	tags = {"bank", "interface", "ui", "resize", "columns", "width"},
	internalName = "bank-resizer"
)
@PluginDependency(BankTagsPlugin.class)
public class BankResizerPlugin extends Plugin
{
	/**
	 * Height of a bank item cell. A dynamic child of the item container that
	 * is this tall is an item; anything else is a tab separator.
	 */
	private static final int ITEM_CELL_HEIGHT = BankLayout.ITEM_HEIGHT;

	static final String INVENTORY_SETUPS_TAG_PREFIX = "_invsetup_";

	/** Pixels kept clear between the widened bank and the edge of the viewport. */
	private static final int EDGE_MARGIN = 4;

	/**
	 * Chrome width assumed when the bank frame cannot be measured.
	 * Deliberately generous: overestimating costs a column, underestimating
	 * pushes the bank past the edge of the client.
	 */
	private static final int FALLBACK_CHROME_WIDTH = 60;

	/**
	 * A script that hands one of the bank's ancestors back to its own width,
	 * which clips the widened bank. It has no name in the api. Identified by
	 * watching which script was running whenever an ancestor changed width: this
	 * one did it ten times out of ten, every time alternating with the size check
	 * putting it back, which is what made the bank flicker.
	 *
	 * Seen while items are held at a gravestone, when the game lays the bank out
	 * more often than it otherwise would.
	 */
	private static final int BANKMAIN_CHROME_RESET = 1972;
	/**
	 * The script that lays out the bank settings menu, which the game runs each
	 * time the bank is opened. It has no name in the api. Identified by watching
	 * which script was running whenever that menu's rows moved: this one always
	 * produces the layout the menu is drawn with, so its result is what gets
	 * remembered and put back.
	 */
	private static final int BANKMAIN_SETTINGS_LAYOUT = 191;

	/**
	 * The gap the game leaves between potion store columns, which is where it
	 * draws the rule. Column one starts one pixel past the end of column zero,
	 * so the columns are a pixel narrower than an even split of the container.
	 */
	private static final int COLUMN_RULE = 1;

	/** Widest an upright rule between potion store columns can be. */
	private static final int DIVIDER_WIDTH = 2;

	/** Narrower than this, a bank line is some other decoration, not a rule. */
	private static final int MIN_RULE_WIDTH = 32;

	/**
	 * The colour the bank draws its own rules in, for when none of them is on
	 * screen to take it from.
	 */
	private static final int RULE_COLOUR = 0x2e2b23;

	/** The lines the bank draws, nearest in kind to the one wanted first. */
	private static final int[] BANK_RULES = {
		InterfaceID.Bankmain.TABS_LINE0,
		InterfaceID.Bankmain.HORIZONTAL_LINE,
		InterfaceID.Bankmain.BOTTOM_LINE4,
		InterfaceID.Bankmain.BOTTOM_LINE6,
		InterfaceID.Bankmain.UNIVERSE_LINE4,
		InterfaceID.Bankmain.DEPOSIT_LINE,
	};

	/** Above this, a measured chrome width is treated as a bad reading. */
	private static final int MAX_PLAUSIBLE_CHROME_WIDTH = 200;

	/**
	 * Widgets inside the bank that must be widened by hand. Deliberately
	 * short.
	 */
	private static final int[] WIDTH_TRACKING = {
		// The title bar is 476 wide in absolute mode, so it would sit short of the
		// right edge of a widened window.
		InterfaceID.Bankmain.TITLE,
	};

	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	@Inject
	private BankResizerConfig config;

	/**
	 * The bank tags plugin, used to detect active tag layouts and reflow them
	 * when "Widen bank tag layouts" is enabled.
	 */
	@Inject
	private BankTagsService bankTagsService;

	@Inject
	private ConfigManager configManager;

	@Inject
	private PluginManager pluginManager;

	/**
	 * Untouched width of every widget this plugin has widened, keyed by
	 * component id. Widths are always assigned as original plus delta rather
	 * than added to, so that repeated layout passes are idempotent.
	 */
	private final Map<Integer, WidgetSize> originalWidths = new HashMap<>();

	/**
	 * Ancestors this plugin has resized, held directly rather than looked up.
	 * The outer slot belongs to the layout interface, not the bank, so it
	 * outlives the bank closing while the bank's own widgets are rebuilt.
	 */
	private final List<Widget> resizedAncestors = new ArrayList<>();

	/**
	 * Row positions of the bank settings menu as the game lays them out, kept
	 * so they can be put back after widening makes it lay them out again.
	 */
	private int[] vanillaSettingsRows;

	/**
	 * Whether this plugin placed the items that are in the bank now. Asking
	 * whether another plugin owns them instead would be asking about the state
	 * this plugin has already changed: a layout can take them over after they
	 * were spread out here, and the spacing left behind is still ours to undo.
	 */
	private boolean itemsLaidOut;

	/** Whether this plugin laid out an active Bank Tags layout. */
	private boolean tagItemsLaidOut;

	/** Whether the item area has been shortened to a row count. */
	private boolean rowsCapped;

	/** The item area as the bank leaves it, taken while it is not shortened. */
	private WidgetSize naturalItems;

	/** The scrollbar as the bank leaves it, taken alongside the item area. */
	private WidgetSize naturalBar;

	/** The line this plugin draws under the last row when the rows are capped. */
	private Widget rowDivider;

	/** So the reason for standing down is said once, not every pass. */
	private boolean reportedBoxed;

	/** Likewise for waiting on a bank that is still being built. */
	private boolean reportedUnframed;

	/**
	 * How the game builds one entry of the potion store, read from a build of
	 * its own. Offsets and an inset rather than positions, so they hold at any
	 * width. Unset until the game has built the store at least once.
	 */
	private int potionColumns = -1;

	private int potionIconOffset;

	private int potionTextOffset;

	private int potionHeartInset;

	/**
	 * Width the bank window was left at by the last layout. Anything that makes
	 * the game work the bank out again, such as the scrollbar appearing, can put
	 * the window back to its own width while leaving the item container at ours,
	 * and without this that goes unnoticed and the items hang off the edge.
	 */
	private int appliedRootWidth = -1;

	/**
	 * Height of the play area the bank was last laid out for. Anything that
	 * changes it, without the client itself being resized, has to be followed.
	 */
	private int appliedPlayAreaHeight = -1;

	/** A widget's width as it was before this plugin touched it. */
	private static final class WidgetSize
	{
		private final int originalWidth;

		private final int widthMode;

		private final int renderedWidth;

		private final int originalHeight;

		private final int heightMode;

		private final int renderedHeight;

		private final int originalX;

		private final int xPositionMode;

		private final int renderedX;

		private final int originalY;

		private final int yPositionMode;

		private final int renderedY;

		private WidgetSize(Widget widget)
		{
			this.originalX = widget.getOriginalX();
			this.xPositionMode = widget.getXPositionMode();
			this.renderedX = widget.getRelativeX();
			this.originalY = widget.getOriginalY();
			this.yPositionMode = widget.getYPositionMode();
			this.renderedY = widget.getRelativeY();
			this.originalWidth = widget.getOriginalWidth();
			this.widthMode = widget.getWidthMode();
			this.renderedWidth = widget.getWidth();
			this.originalHeight = widget.getOriginalHeight();
			this.heightMode = widget.getHeightMode();
			this.renderedHeight = widget.getHeight();
		}
	}

	/**
	 * Whether this plugin currently has the bank in a non-vanilla layout.
	 * Lets the vanilla column count be a genuine no-op while still undoing
	 * our own work if the user turns the column count back down.
	 */
	private boolean modified;

	/**
	 * The chain measured while the bank was still as the game drew it. Held for
	 * the life of the interface: the rule that finds it reads the width modes
	 * this plugin overwrites, so measuring again would read back its own work.
	 */
	private BankRoom room;

	/** Column count asked for when the bank was opened, held until it closes. */
	private int latchedColumns = -1;

	/** Column count and canvas width of the last layout actually applied. */
	private int appliedColumns = -1;

	private boolean appliedWidenTagLayouts;

	private InventorySetupsAlignment appliedInventorySetupsAlignment;

	private int appliedCanvasWidth = -1;

	/** Canvas height the current layout was worked out against. */
	private int appliedCanvasHeight = -1;

	@Provides
	BankResizerConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(BankResizerConfig.class);
	}

	@Override
	protected void startUp() throws Exception
	{
		clientThread.invokeLater(this::applyLayout);
	}

	@Override
	protected void shutDown() throws Exception
	{
		clientThread.invokeLater(() ->
		{
			unpinSettingsMenu();
			restoreLayout();
			restoreAncestors();

			// After the ancestors, not before: the potion store is laid out from the
			// width it has, and it only gets its own width back once they do.
			spreadPotionEntries();
			resetState();
		});
	}

	@Subscribe
	public void onScriptPostFired(ScriptPostFired event)
	{
		if (event.getScriptId() == BANKMAIN_SETTINGS_LAYOUT)
		{
			saveSettingsRows();
		}

		// Straight after it, so that no frame is drawn with the bank clipped. The
		// size check would put it right a moment later on its own, which is what
		// the flicker was.
		if (event.getScriptId() == BANKMAIN_CHROME_RESET)
		{
			applyLayout();
		}

		if (event.getScriptId() == ScriptID.POTIONSTORE_BUILD)
		{
			savePotionLayout();
		}

		// Putting the chatbox up, as asking how many to withdraw does, takes the
		// space back from anything that had grown the bank into it. Waiting for
		// the next size check to notice leaves the bank over the chatbox for up to
		// a tick, so it is laid out again in the same cycle it was put up.
		if (event.getScriptId() == ScriptID.CHAT_PROMPT_INIT
			|| event.getScriptId() == ScriptID.BUILD_CHATBOX)
		{
			applyLayout();
		}

		// bankmain_build calls bankmain_finishbuilding as its final statement, so
		// by the time this fires the vanilla layout and scroll size are settled.
		if (event.getScriptId() == ScriptID.BANKMAIN_BUILD
			|| event.getScriptId() == ScriptID.BANKMAIN_FINISHBUILDING
			|| event.getScriptId() == ScriptID.BANKMAIN_SIZE_CHECK)
		{
			applyLayout();
		}
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (!BankResizerConfig.GROUP.equals(event.getGroup()))
		{
			return;
		}

		// No check for an open bank here.
		clientThread.invokeLater(this::applyLayout);
	}

	@Subscribe
	public void onWidgetClosed(WidgetClosed event)
	{
		if (event.getGroupId() == InterfaceID.BANKMAIN && event.isUnload())
		{
			restoreAncestors();
			resetState();
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		if (event.getGameState() == GameState.LOGIN_SCREEN)
		{
			resetState();
		}
	}

	/**
	 * Widens the bank chrome and lays the item grid out again at the
	 * configured column count. Safe to call when the bank is closed, in which
	 * case it does nothing.
	 */
	private void applyLayout()
	{
		pinSettingsMenu();
		trackSettingsRows();

		Widget items = client.getWidget(InterfaceID.Bankmain.ITEMS);
		if (items == null || items.isHidden())
		{
			return;
		}

		// Before any of the early returns below.
		spreadPotionEntries();

		// Fixed mode lays the interface out differently and the measurement
		// that bounds the width finds the whole canvas rather than the game
		// area, so extra columns ran out over the inventory and minimap.
		if (!client.isResized())
		{

			if (modified)
			{
				restoreLayout();
				restoreAncestors();
				spreadPotionEntries();
				originalWidths.clear();
				room = null;
				modified = false;
			}

			latchedColumns = BankLayout.VANILLA_COLUMNS;
			return;
		}

		// Another plugin has restyled the interface and is holding the bank window
		// to its own width. Widening it turns into a tug of war that it wins many
		// times a second, leaving the items spread wider than the frame around
		// them. Better to leave the bank alone than to fight for it.
		if (room().isBoxed())
		{
			if (modified)
			{
				restoreLayout();
				restoreAncestors();
				spreadPotionEntries();
				originalWidths.clear();
				modified = false;
			}

			if (!reportedBoxed)
			{
				reportedBoxed = true;
				log.debug("Leaving the bank alone: it is inside a box {} wide and {} tall,"
					+ " on a {} wide client, so another plugin is placing it.",
					room().getLimit(), room().getHeightLimit(), client.getCanvasWidth());
			}

			latchedColumns = BankLayout.VANILLA_COLUMNS;
			return;
		}

		// Nothing is measured off a bank that is still being built. Every width
		// set here is worked out from the widths first found, and the bank passes
		// through states where its frame is narrower than the items it is about to
		// hold. A baseline taken there leaves the bank a sliver wide for as long as
		// it stays open, because it is consistent with itself and so never looks
		// wrong to the check that would otherwise put it right.
		if (!framed())
		{
			return;
		}

		capRows(items);

		int columns = resolveColumns();
		// Vanilla width and vanilla height together mean there is nothing to do.
		// A row count on its own still has to be applied, so it cannot short
		// circuit here just because the width is unchanged.
		if (columns == BankLayout.VANILLA_COLUMNS)
		{
			// Only undo our own work if there is any, then leave the bank alone.
			if (modified)
			{
				restoreLayout();
				modified = false;
			}

			return;
		}

		int targetWidth = BankLayout.containerWidthFor(columns);
		int canvasWidth = client.getCanvasWidth();
		int canvasHeight = client.getCanvasHeight();

		// A resize invalidates everything measured so far: the play area, the
		// ancestor widths, and the sizes saved to undo them by.
		if (modified && (canvasWidth != appliedCanvasWidth || canvasHeight != appliedCanvasHeight))
		{
			restoreLayout();
			restoreAncestors();
			spreadPotionEntries();
			originalWidths.clear();
			room = null;

			modified = false;
			latchedColumns = BankLayout.VANILLA_COLUMNS;
			appliedCanvasWidth = canvasWidth;
			appliedCanvasHeight = canvasHeight;

			// One redraw so the bank is usable straight away rather than at the
			// next rebuild.
			Widget root = client.getWidget(InterfaceID.Bankmain.UNIVERSE);
			if (root != null)
			{
				root.revalidateScroll();
			}

			return;
		}

		if (isUpToDate(items, columns, canvasWidth, targetWidth))
		{
			if (hasActiveTagLayout())
			{
				applyTagLayout(items, columns, targetWidth);
			}
			return;
		}

		int delta = targetWidth - BankLayout.VANILLA_CONTAINER_WIDTH;

		// The one line kept for support: it fires only when the plugin actually
		// changes the bank, so a report says at once whether it was involved.
		log.debug("Laying out bank at {} columns, container width {}", columns, targetWidth);

		// Before resizeChrome, and it has to stay that way.
		pinTabsLeft(delta);
		resizeChrome(delta);
		shiftBottomRow(delta);
		setWidth(items, targetWidth);

		if (hasActiveTagLayout())
		{
			itemsLaidOut = false;
			applyTagLayout(items, columns, targetWidth);
		}
		else if (hasHubTagLayout())
		{
			// Left entirely alone, scroll height included: that plugin works out
			// drags and draws missing items from its own 8 column positions.
			itemsLaidOut = false;
			tagItemsLaidOut = false;
		}
		else if (!itemsOwnedByAnotherPlugin(items))
		{
			layoutItems(items, columns, targetWidth);
			itemsLaidOut = true;
			tagItemsLaidOut = false;
		}

		// Widening the window makes the game lay the settings menu out again, so
		// its rows are put back in the same pass rather than a tick later.
		Widget window = client.getWidget(InterfaceID.Bankmain.UNIVERSE);
		appliedRootWidth = window == null ? -1 : window.getOriginalWidth();

		modified = true;
		trackSettingsRows();

		appliedColumns = columns;
		appliedWidenTagLayouts = config.widenBankTagLayouts();
		appliedInventorySetupsAlignment = config.inventorySetupsAlignment();
		appliedPlayAreaHeight = room().getHeightLimit();
		appliedCanvasWidth = canvasWidth;
		appliedCanvasHeight = canvasHeight;
	}

	/**
	 * Whether every ancestor this plugin widened is still as wide as it was left.
	 * Anything that lays the interface out again can hand one back to its own
	 * width, and the bank is then clipped by it.
	 */
	private boolean chromeIntact(int delta)
	{
		for (Widget node : room().getChain())
		{
			if (node == null)
			{
				continue;
			}

			// Only ones already measured. Measuring here would take the width this
			// plugin gave it for the width it came with.
			WidgetSize size = originalWidths.get(node.getId());
			if (size == null)
			{
				continue;
			}

			if (node.getOriginalWidth() != size.renderedWidth + delta)
			{
				return false;
			}
		}

		return true;
	}
	/**
	 * Whether the bank already carries the layout we would apply, in which
	 * case there is nothing to do. This is what keeps the plugin off the hot
	 * path.
	 */
	private boolean isUpToDate(Widget items, int columns, int canvasWidth, int targetWidth)
	{
		Widget root = client.getWidget(InterfaceID.Bankmain.UNIVERSE);

		return modified
			&& columns == appliedColumns
			&& config.widenBankTagLayouts() == appliedWidenTagLayouts
			&& config.inventorySetupsAlignment() == appliedInventorySetupsAlignment
			&& canvasWidth == appliedCanvasWidth
			&& items.getOriginalWidth() == targetWidth
			&& root != null
			&& root.getOriginalWidth() == appliedRootWidth

			// The window sits inside the ancestors, so one of them being put back to
			// its own width clips the window without changing it. Everything checked
			// above still matched, so the bank was left looking slimmed with its
			// right side cut off and nothing noticed.
			&& chromeIntact(targetWidth - BankLayout.VANILLA_CONTAINER_WIDTH)

			// The bank is given the height of the play area, so it has to be given it
			// again when that changes. It changes without the client being resized:
			// a plugin that grows the bank into the space the chatbox leaves gives it
			// back as soon as anything puts the chatbox up, such as the prompt for
			// how many to withdraw, and the bank was left hanging over it.
			&& room().getHeightLimit() == appliedPlayAreaHeight;
	}

	private void restoreLayout()
	{
		// Hidden, not absent, still needs undoing: the bank can be showing the
		// settings menu while this runs, and the ancestors are put back regardless,
		// so bailing on hidden leaves a narrow frame around items still spread for
		// a wide one.
		Widget items = client.getWidget(InterfaceID.Bankmain.ITEMS);
		if (items == null)
		{
			return;
		}
		// The row cap goes with it, so turning the plugin off gives the whole bank
		// back and not only its width.
		Widget scrollbar = client.getWidget(InterfaceID.Bankmain.SCROLLBAR);
		if (scrollbar != null)
		{
			uncapRows(items, scrollbar);
		}

		resizeChrome(0);
		pinTabsLeft(0);
		shiftBottomRow(0);
		setWidth(items, BankLayout.VANILLA_CONTAINER_WIDTH);

		// Whoever owns the items now, the spacing they are sitting at is this
		// plugin's, and the frame around them has just been narrowed. Leaving it
		// hangs the rightmost columns off the edge, where they are cut off.
		if (itemsLaidOut && !hasHubTagLayout())
		{
			layoutItems(items, BankLayout.VANILLA_COLUMNS, BankLayout.VANILLA_CONTAINER_WIDTH);
			itemsLaidOut = false;
		}

		if (tagItemsLaidOut)
		{
			layoutTagItems(items, BankLayout.VANILLA_COLUMNS, BankLayout.VANILLA_CONTAINER_WIDTH, false);
			tagItemsLaidOut = false;
		}
	}

	private boolean hasActiveTagLayout()
	{
		return bankTagsService != null && bankTagsService.getActiveLayout() != null;
	}

	/**
	 * Whether the open tag is arranged by the Plugin Hub's Bank Tag Layouts. It
	 * places items after this plugin has run and marks them in no way, so this
	 * goes by its settings, using the same rules it does.
	 */
	private boolean hasHubTagLayout()
	{
		String tag = bankTagsService == null ? null : bankTagsService.getActiveTag();
		if (!HubTagLayouts.canArrange(tag))
		{
			return false;
		}

		String key = HubTagLayouts.LAYOUT_KEY_PREFIX + tag;

		// A layout saved in the built-in Bank Tags takes the tag over.
		if (configManager.getConfiguration(BankTagsPlugin.CONFIG_GROUP, key) != null)
		{
			return false;
		}

		boolean onByDefault = Boolean.parseBoolean(
			configManager.getConfiguration(HubTagLayouts.GROUP, HubTagLayouts.ON_BY_DEFAULT_KEY));
		if (!HubTagLayouts.isEnabled(configManager.getConfiguration(HubTagLayouts.GROUP, key), onByDefault))
		{
			return false;
		}

		// Its settings outlive it being turned off or removed.
		for (Plugin plugin : pluginManager.getPlugins())
		{
			if (HubTagLayouts.PLUGIN_NAME.equals(plugin.getName()))
			{
				return pluginManager.isPluginActive(plugin);
			}
		}

		return false;
	}

	private boolean isInventorySetupTag()
	{
		String tag = bankTagsService == null ? null : bankTagsService.getActiveTag();
		return tag != null && tag.startsWith(INVENTORY_SETUPS_TAG_PREFIX);
	}

	private void applyTagLayout(Widget items, int columns, int targetWidth)
	{
		if (isInventorySetupTag())
		{
			if (config.inventorySetupsAlignment() == InventorySetupsAlignment.RIGHT)
			{
				layoutTagItems(items, columns, targetWidth, true);
				tagItemsLaidOut = true;
			}
			else if (tagItemsLaidOut)
			{
				layoutTagItems(items, BankLayout.VANILLA_COLUMNS, BankLayout.VANILLA_CONTAINER_WIDTH, false);
				tagItemsLaidOut = false;
			}
		}
		else if (config.widenBankTagLayouts())
		{
			layoutTagItems(items, columns, targetWidth, false);
			tagItemsLaidOut = true;
		}
		else if (tagItemsLaidOut)
		{
			layoutTagItems(items, BankLayout.VANILLA_COLUMNS, BankLayout.VANILLA_CONTAINER_WIDTH, false);
			tagItemsLaidOut = false;
		}
	}

	/** Whether another plugin, not the game script, is placing the items. */
	private boolean itemsOwnedByAnotherPlugin(Widget items)
	{
		if (hasActiveTagLayout())
		{
			return true;
		}

		// A layout pads its empty slots out to exactly one cell plus one gap,
		// 48x36, so that its grid closes up.
		Widget[] children = items.getDynamicChildren();
		if (children == null)
		{
			return false;
		}

		for (Widget child : children)
		{
			if (child == null || child.isSelfHidden())
			{
				continue;
			}

			if (child.getOriginalWidth() == BankLayout.COLUMN_PITCH
				&& child.getOriginalHeight() == BankLayout.ROW_PITCH)
			{
				return true;
			}
		}

		return false;
	}

	/** Column count to use, capped to what the viewport can hold. */
	private int resolveColumns()
	{
		if (latchedColumns < 0)
		{
			// Fit to width is latched as "as many as possible" rather than as a
			// number, so that it still follows a client resized while the bank is
			// open, which is the one case where relaying out is wanted.
			latchedColumns = config.fitToWidth() ? Integer.MAX_VALUE : config.columns();
		}

		int limit = BankLayout.maxColumnsFor(availableContainerWidth());

		return Math.max(BankLayout.VANILLA_COLUMNS, Math.min(latchedColumns, limit));
	}

	/** The bank's room to grow, measured once while the tree is untouched. */
	private BankRoom room()
	{
		if (room == null)
		{
			room = BankRoom.measure(client.getWidget(InterfaceID.Bankmain.UNIVERSE),
				client.getCanvasWidth(), client.getCanvasHeight());

		}

		return room;
	}

	/**
	 * Shortens the part of the bank the items are in, so only so many rows show
	 * at a time and the rest is scrolled to. The bank window itself is left the
	 * size it was: this takes room away from the items, not from the bank.
	 *
	 * Done before the plugin gives up for any other reason, so it works at eight
	 * columns and in the layouts where the width is left alone.
	 */
	private void capRows(Widget items)
	{
		Widget scrollbar = client.getWidget(InterfaceID.Bankmain.SCROLLBAR);
		if (scrollbar == null)
		{
			return;
		}

		// The item area and scrollbar as the bank leaves them. Taken while this
		// plugin has not shortened them, rather than from the saved size, which is
		// captured as the bank is still being built and is far shorter.
		if (!rowsCapped)
		{
			naturalItems = new WidgetSize(items);
			naturalBar = new WidgetSize(scrollbar);
		}

		if (!config.limitRows())
		{
			uncapRows(items, scrollbar);
			return;
		}

		int rows = Math.max(BankResizerConfig.MIN_ROWS,
			Math.min(BankResizerConfig.MAX_ROWS, config.rows()));
		int height = rows * BankLayout.ROW_PITCH;

		// Only ever shorter. Asking for more rows than the bank has room for
		// would mean growing it, which is not what this setting is for.
		if (naturalItems == null || height >= naturalItems.renderedHeight)
		{
			return;
		}

		rowsCapped = true;
		shorten(items, naturalItems, height);
		shorten(scrollbar, naturalBar, height);
		drawRowDivider(items, height);
	}

	/**
	 * Draws a line where the items now stop, so the room taken off the bottom
	 * reads as the edge of the list rather than as the bank having lost its
	 * lower rows.
	 *
	 * The bank draws its own rules as hairlines of one colour, so this is one of
	 * those, in a colour taken from the bank rather than chosen here.
	 */
	private void drawRowDivider(Widget items, int height)
	{
		Widget parent = items.getParent();
		if (parent == null)
		{
			return;
		}

		// Held to the item area and no wider. Worked out in canvas pixels and then
		// brought back into the parent's own space, because the item area and this
		// line need not share a parent, and a coordinate from one is meaningless
		// in the other.
		Point anchor = parent.getCanvasLocation();
		Point corner = items.getCanvasLocation();
		if (anchor == null || corner == null)
		{
			return;
		}

		Widget rule = bankRule();
		Widget divider = divider(parent);

		divider.setTextColor(rule == null ? RULE_COLOUR : rule.getTextColor());
		divider.setXPositionMode(WidgetPositionMode.ABSOLUTE_LEFT);
		divider.setYPositionMode(WidgetPositionMode.ABSOLUTE_TOP);
		divider.setWidthMode(WidgetSizeMode.ABSOLUTE);
		divider.setHeightMode(WidgetSizeMode.ABSOLUTE);
		divider.setOriginalX(corner.getX() - anchor.getX());
		divider.setOriginalY(corner.getY() - anchor.getY() + height);
		divider.setOriginalWidth(items.getWidth());
		// Flat: the bank's own rules are drawn as a line from one corner to the
		// other, and a height of zero is what makes that line horizontal.
		divider.setOriginalHeight(0);
		divider.setHidden(false);
		divider.revalidate();

	}

	/**
	 * The line to draw on, which is the one this plugin made and no other. The
	 * bank keeps dozens of widgets of its own on this parent and replaces them
	 * as it rebuilds, so the line is recognised by being the very one made here;
	 * recognising it by kind would mean taking over one of the bank's own lines
	 * the moment it put one here.
	 *
	 * A rebuild takes ours with it, and then a new one is made.
	 */
	private Widget divider(Widget parent)
	{
		for (Widget drawn : parent.getDynamicChildren())
		{
			if (drawn == rowDivider)
			{
				return rowDivider;
			}
		}

		rowDivider = parent.createChild(-1, WidgetType.LINE);
		return rowDivider;
	}

	/**
	 * One of the rules the bank draws, to take the colour from. They are all
	 * lines of a single colour; the ones wanted here are the long horizontal
	 * ones, not the short uprights between the buttons.
	 */
	private Widget bankRule()
	{
		for (int id : BANK_RULES)
		{
			Widget rule = client.getWidget(id);
			if (rule == null
				|| rule.getType() != WidgetType.LINE
				|| rule.getHeight() != 0
				|| rule.getWidth() < MIN_RULE_WIDTH)
			{
				continue;
			}

			return rule;
		}

		return null;
	}

	/**
	 * Shortens a widget to this height and holds its top where the bank had it,
	 * so the room taken away comes off the bottom. Pinning the top is the point:
	 * the bank places the item area from its bottom edge, so shortening it alone
	 * slides the items down and opens the gap above them instead.
	 */
	private void shorten(Widget widget, WidgetSize was, int height)
	{
		if (widget.getHeightMode() == WidgetSizeMode.ABSOLUTE
			&& widget.getOriginalHeight() == height
			&& widget.getYPositionMode() == WidgetPositionMode.ABSOLUTE_TOP
			&& widget.getOriginalY() == was.renderedY)
		{
			return;
		}

		widget.setHeightMode(WidgetSizeMode.ABSOLUTE);
		widget.setOriginalHeight(height);
		widget.setYPositionMode(WidgetPositionMode.ABSOLUTE_TOP);
		widget.setOriginalY(was.renderedY);
		widget.revalidate();
	}

	/** Hands the item area and scrollbar their own height and place back. */
	private void uncapRows(Widget items, Widget scrollbar)
	{
		if (!rowsCapped)
		{
			return;
		}

		// By mode rather than by pixels, so they go on following the bank.
		restoreBox(items, naturalItems);
		restoreBox(scrollbar, naturalBar);
		hideRowDivider();
		rowsCapped = false;
	}

	/**
	 * Takes the line away. Hidden rather than deleted: deleting it would mean
	 * clearing the dynamic children of a widget this plugin does not own.
	 */
	private void hideRowDivider()
	{
		if (rowDivider != null)
		{
			rowDivider.setHidden(true);
		}
	}

	/** Puts a widget back on its own height and vertical placement. */
	private void restoreBox(Widget widget, WidgetSize size)
	{
		if (size == null)
		{
			return;
		}

		widget.setHeightMode(size.heightMode);
		widget.setOriginalHeight(size.originalHeight);
		widget.setYPositionMode(size.yPositionMode);
		widget.setOriginalY(size.originalY);
		widget.revalidate();
	}

	/**
	 * Whether the bank is built enough to measure, and if it was measured too
	 * early, putting that right.
	 *
	 * Every width this plugin sets is worked out from the widths it first finds.
	 * The bank is reachable before it has been laid out, when it has no width at
	 * all, and a baseline taken then leaves the whole bank a sliver wide: the
	 * widths set from it agree with each other, so nothing afterwards sees
	 * anything wrong, and it lasts until the bank is closed and opened again.
	 */
	private boolean framed()
	{
		Widget window = client.getWidget(InterfaceID.Bankmain.UNIVERSE);
		if (window == null)
		{
			return false;
		}

		WidgetSize baseline = originalWidths.get(window.getId());
		if (baseline != null && baseline.renderedWidth < BankLayout.VANILLA_CONTAINER_WIDTH)
		{
			// Taken before the bank had been laid out. The mode and the authored
			// width alongside it are sound, since neither depends on when they were
			// read, so the window goes back on those and is measured again.
			log.debug("Putting the bank back: its width was taken as {} before it had"
				+ " been laid out, which is what leaves it a sliver wide.",
				baseline.renderedWidth);

			window.setWidthMode(baseline.widthMode);
			window.setOriginalWidth(baseline.originalWidth);
			window.revalidate();
			originalWidths.remove(window.getId());
			room = null;
			return false;
		}

		// The bank itself, before anything else: the chain below is empty until the
		// interface has been built, and an empty chain has nothing to disagree with,
		// so on its own it would wave through exactly the passes worth refusing.
		List<Widget> chain = window.getWidth() < BankLayout.VANILLA_CONTAINER_WIDTH
			? new ArrayList<>() : room().getChain();

		if (chain.isEmpty())
		{
			if (!reportedUnframed)
			{
				reportedUnframed = true;
				log.debug("Waiting: the bank is {} wide so far, and the widgets holding it"
					+ " are not in place, so there is nothing worth measuring yet.",
					window.getWidth());
			}

			room = null;
			return false;
		}

		for (Widget node : chain)
		{
			if (node == null || node.getWidth() >= BankLayout.VANILLA_CONTAINER_WIDTH)
			{
				continue;
			}

			if (!reportedUnframed)
			{
				reportedUnframed = true;
				log.debug("Waiting: something holding the bank is {} wide so far, narrower"
					+ " than the {} its items need, so there is nothing worth measuring yet.",
					node.getWidth(), BankLayout.VANILLA_CONTAINER_WIDTH);
			}

			room = null;
			return false;
		}

		return true;
	}

	/** Widest the item container may become without leaving the viewport. */
	private int availableContainerWidth()
	{
		int canvasWidth = client.getCanvasWidth();
		Widget root = client.getWidget(InterfaceID.Bankmain.UNIVERSE);
		if (root == null || canvasWidth <= 0)
		{
			return BankLayout.VANILLA_CONTAINER_WIDTH;
		}

		// The play area, which does not change as the bank grows.
		int maxWindow = room().getLimit() - 2 * EDGE_MARGIN;

		return maxWindow - measuredChrome();
	}

	/** Bank window width that is not item grid. Live: 488 less 460, so 28. */
	private int measuredChrome()
	{
		Widget root = client.getWidget(InterfaceID.Bankmain.UNIVERSE);
		if (root == null || root.getWidthMode() != WidgetSizeMode.ABSOLUTE)
		{
			return FALLBACK_CHROME_WIDTH;
		}

		int chrome = originalWidthOf(root) - BankLayout.VANILLA_CONTAINER_WIDTH;
		if (chrome < 0 || chrome > MAX_PLAUSIBLE_CHROME_WIDTH)
		{
			return FALLBACK_CHROME_WIDTH;
		}

		return chrome;
	}

	/**
	 * Applies {@code delta} extra pixels of width to each chrome widget.
	 * Skips anything not sized in {@code ABSOLUTE} mode.
	 */
	private void resizeChrome(int delta)
	{
		// The bank window and every fixed-width ancestor holding it. Widening
		// the window alone leaves it inside a 512 wide slot that clips it.
		Widget root = client.getWidget(InterfaceID.Bankmain.UNIVERSE);
		BankRoom room = room();
		List<Widget> chain = room.getChain();
		int playAreaHeight = room.getHeightLimit();

		for (int i = chain.size() - 1; i >= 0; i--)
		{
			Widget node = chain.get(i);
			WidgetSize size = savedSize(node);

			if (delta == 0)
			{
				if (i == 0)
				{
					// The bank window resolves correctly, so it can have its real
					// mode back and go on tracking the window vertically.
					node.setWidthMode(size.widthMode);
					node.setOriginalWidth(size.originalWidth);
					node.setHeightMode(size.heightMode);
					node.setOriginalHeight(size.originalHeight);
				}
				else
				{
					// Ancestors cannot be restored by mode.
					node.setWidthMode(WidgetSizeMode.ABSOLUTE);
					node.setOriginalWidth(size.renderedWidth);
					node.setHeightMode(WidgetSizeMode.ABSOLUTE);
					node.setOriginalHeight(size.renderedHeight);
				}

				node.revalidate();
				continue;
			}

			// Set the width outright rather than letting the client derive
			// it.
			node.setWidthMode(WidgetSizeMode.ABSOLUTE);
			node.setOriginalWidth(size.renderedWidth + delta);

			// Same problem vertically, and worse: revalidating the interface
			// root grew it from the play area's 550 to the full 715 canvas,
			// so the bank sat in a container 165px too tall and its lower
			if (i > 0 && playAreaHeight > 0)
			{
				node.setHeightMode(WidgetSizeMode.ABSOLUTE);
				node.setOriginalHeight(playAreaHeight);
			}

			if (!resizedAncestors.contains(node))
			{
				resizedAncestors.add(node);
			}

			node.revalidate();
		}

		// Refresh the bank's own group so its inner chrome picks up the new window
		// width. These are children of the window, so the walk above did not reach
		// them.
		if (root != null)
		{
			root.revalidateScroll();
		}

		for (int componentId : WIDTH_TRACKING)
		{
			Widget widget = client.getWidget(componentId);
			if (widget == null)
			{
				continue;
			}

			if (widget.getWidthMode() != WidgetSizeMode.ABSOLUTE)
			{
				continue;
			}

			setWidth(widget, originalWidthOf(widget) + delta);
		}
	}

	private void pinTabsLeft(int delta)
	{
		Widget tabs = client.getWidget(InterfaceID.Bankmain.TABS);
		if (tabs == null)
		{
			return;
		}

		WidgetSize size = savedSize(tabs);

		if (delta == 0)
		{
			tabs.setXPositionMode(size.xPositionMode);
			tabs.setOriginalX(size.originalX);
		}
		else
		{
			tabs.setXPositionMode(WidgetPositionMode.ABSOLUTE_LEFT);
			tabs.setOriginalX(size.renderedX);
		}

		tabs.revalidate();
	}

	private void shiftBottomRow(int delta)
	{
		Widget bottom = client.getWidget(InterfaceID.Bankmain.BOTTOM);
		if (bottom == null)
		{
			return;
		}

		Widget[] children = bottom.getStaticChildren();
		if (children == null)
		{
			return;
		}

		int split = originalWidthOf(bottom) / 2;
		for (Widget child : children)
		{
			if (child == null || child.getXPositionMode() != WidgetPositionMode.ABSOLUTE_LEFT)
			{
				continue;
			}

			WidgetSize size = savedSize(child);
			if (size.originalX < split)
			{
				continue;
			}

			child.setOriginalX(size.originalX + delta);
			child.revalidate();
		}
	}

	/**
	 * Holds the bank settings menu at the width the game laid it out for. Its
	 * rows are two columns, the left one anchored right and the right one
	 * anchored left, so a wider container slides them into each other.
	 */
	private void pinSettingsMenu()
	{
		Widget menu = client.getWidget(InterfaceID.Bankmain.MENU_CONTAINER);
		Widget root = client.getWidget(InterfaceID.Bankmain.UNIVERSE);
		if (menu == null || root == null)
		{
			return;
		}

		// Saved as a mode and an inset rather than a resolved width, so it stays
		// correct even if the first pass happens with the bank already widened.
		WidgetSize size = savedSize(menu);
		if (size.widthMode != WidgetSizeMode.MINUS)
		{
			return;
		}

		int vanilla = originalWidthOf(root) - size.originalWidth;
		if (vanilla <= 0
			|| (menu.getWidthMode() == WidgetSizeMode.ABSOLUTE && menu.getOriginalWidth() == vanilla))
		{
			return;
		}

		menu.setWidthMode(WidgetSizeMode.ABSOLUTE);
		menu.setOriginalWidth(vanilla);
		menu.revalidate();
	}

	/**
	 * Remembers where the game just put the rows of the bank settings menu.
	 * Only called straight after the game has laid that menu out, because the
	 * rows keep whatever positions they were left with between bank opens, so
	 * reading them at any other moment can pick up our own work.
	 */
	private void saveSettingsRows()
	{
		Widget menu = client.getWidget(InterfaceID.Bankmain.MENU_CONTAINER);
		if (menu == null)
		{
			return;
		}

		Widget[] rows = menu.getStaticChildren();
		if (rows == null)
		{
			return;
		}

		int[] saved = new int[rows.length];
		for (int i = 0; i < rows.length; i++)
		{
			// The drawn position, not the original. The game sets where a row is
			// drawn before the value it was positioned from catches up, so reading
			// the latter here returns whatever this plugin left behind last time.
			saved[i] = rows[i] == null ? 0 : rows[i].getRelativeY();
		}

		vanillaSettingsRows = saved;
	}


	/**
	 * Keeps the rows of the bank settings menu where the game first put them.
	 * Widening the window makes the game lay that menu out again, and it works
	 * its rows out from the width of the window rather than of the menu, which
	 * drops the first three rows on top of the next two.
	 */
	private void trackSettingsRows()
	{
		// Nothing to put back when the bank is its normal width, and the game is
		// free to lay the menu out however it likes.
		if (!modified)
		{
			return;
		}

		Widget menu = client.getWidget(InterfaceID.Bankmain.MENU_CONTAINER);
		if (menu == null)
		{
			return;
		}

		Widget[] rows = menu.getStaticChildren();
		if (rows == null)
		{
			return;
		}

		if (vanillaSettingsRows == null || vanillaSettingsRows.length != rows.length)
		{
			return;
		}

		for (int i = 0; i < rows.length; i++)
		{
			Widget row = rows[i];
			if (row == null || row.getOriginalY() == vanillaSettingsRows[i])
			{
				continue;
			}

			row.setOriginalY(vanillaSettingsRows[i]);

			// Revalidating the menu itself makes the game lay it out again, which is
			// what moved the rows in the first place. Each row is settled on its own.
			row.revalidate();
		}
	}


	/** Gives the settings menu back to the game. */
	private void unpinSettingsMenu()
	{
		Widget menu = client.getWidget(InterfaceID.Bankmain.MENU_CONTAINER);
		if (menu == null)
		{
			return;
		}

		WidgetSize size = originalWidths.get(menu.getId());
		if (size == null)
		{
			return;
		}

		menu.setWidthMode(size.widthMode);
		menu.setOriginalWidth(size.originalWidth);
		menu.revalidate();
	}


	/**
	 * Collects the potion store entries as {first child, one past its last,
	 * block x, block y}. An entry runs from its background to the next one.
	 */
	private List<int[]> potionEntries(Widget[] children)
	{
		List<int[]> entries = new ArrayList<>();

		for (int i = 0; i < children.length; i++)
		{
			Widget child = children[i];
			if (child == null || child.isSelfHidden()
				|| child.getOriginalHeight() > BankLayout.ROW_PITCH)
			{
				continue;
			}

			if (isEntryBackground(child))
			{
				if (!entries.isEmpty())
				{
					entries.get(entries.size() - 1)[1] = i;
				}

				entries.add(new int[]{i, children.length, child.getOriginalX(),
					child.getOriginalY()});
			}
		}

		// Reading order within a row, so the leftmost entry of a row is its first
		// column however the entries happen to be placed at the moment.
		entries.sort((a, b) -> a[3] != b[3]
			? Integer.compare(a[3], b[3])
			: a[2] != b[2] ? Integer.compare(a[2], b[2]) : Integer.compare(a[0], b[0]));

		return entries;
	}

	/**
	 * Width of one entry in a container this wide. The rules between the columns
	 * take a pixel each, which the game allows for and this has to as well, or
	 * every column after the first sits a pixel left of where the game puts it.
	 */
	private int potionEntryWidth(int containerWidth, int columns)
	{
		return columns > 0
			? (containerWidth - (columns - 1) * COLUMN_RULE) / columns
			: 0;
	}

	/** How many entries the busiest row holds. */
	private int potionColumnsIn(List<int[]> byRow)
	{
		int columns = 0;
		int perRow = 0;
		int atY = Integer.MIN_VALUE;

		for (int[] entry : byRow)
		{
			perRow = entry[3] == atY ? perRow + 1 : 1;
			atY = entry[3];
			columns = Math.max(columns, perRow);
		}

		return columns;
	}

	/**
	 * Records how the game builds an entry, from a build it has just done.
	 *
	 * Offsets and an inset are kept, never positions: those hold at any width,
	 * so one reading describes the store however wide the bank later becomes.
	 * Reading them back off the entries instead, as this used to, measured work
	 * this plugin had already done and drifted further from the game each time.
	 */
	private void savePotionLayout()
	{
		Widget items = client.getWidget(InterfaceID.Bankmain.POTIONSTORE_ITEMS);
		if (items == null)
		{
			return;
		}

		Widget[] children = items.getDynamicChildren();
		if (children == null)
		{
			return;
		}

		List<int[]> byRow = potionEntries(children);
		int columns = potionColumnsIn(byRow);
		if (byRow.size() < 2 || columns <= 0)
		{
			return;
		}

		int entryWidth = potionEntryWidth(items.getWidth(), columns);
		int heart = commonOffset(children, byRow, Part.HEART);
		if (entryWidth <= 0 || heart <= 0 || heart >= entryWidth)
		{
			return;
		}

		potionColumns = columns;
		potionIconOffset = commonOffset(children, byRow, Part.ICON);
		potionTextOffset = commonOffset(children, byRow, Part.TEXT);
		potionHeartInset = entryWidth - heart;

	}

	/**
	 * Lays the potion store out for the width it has now, from the reading taken
	 * when the game built it. At the bank's normal width that reproduces the
	 * game's own layout, so turning the plugin off restores the store whatever
	 * state it was left in.
	 */
	private void spreadPotionEntries()
	{
		if (potionColumns <= 0)
		{
			return;
		}

		// Hidden is no reason to leave it: the store keeps what it was given
		// between openings, so it is put right whether or not it is showing.
		Widget items = client.getWidget(InterfaceID.Bankmain.POTIONSTORE_ITEMS);
		if (items == null)
		{
			return;
		}

		Widget[] children = items.getDynamicChildren();
		if (children == null)
		{
			return;
		}

		List<int[]> byRow = potionEntries(children);
		if (byRow.size() < 2)
		{
			return;
		}

		int entryWidth = potionEntryWidth(items.getWidth(), potionColumns);
		if (entryWidth <= potionHeartInset)
		{
			return;
		}

		int column = 0;
		int row = Integer.MIN_VALUE;

		for (int[] entry : byRow)
		{
			column = entry[3] == row ? column + 1 : 0;
			row = entry[3];

			int base = column * (entryWidth + COLUMN_RULE);

			for (int i = entry[0]; i < entry[1]; i++)
			{
				Widget child = children[i];
				if (child == null || child.isSelfHidden()
					|| child.getOriginalHeight() > BankLayout.ROW_PITCH
					|| !partOfEntry(child, entry))
				{
					continue;
				}

				placePart(child, base, entryWidth);
			}
		}

		// The rules between the columns are taller than a row, so the loop above
		// steps over them. The game draws one per section on the column boundary
		// and never moves it again.
		for (Widget child : children)
		{
			if (child == null || child.isSelfHidden() || !isColumnDivider(child)
				|| child.getOriginalX() == entryWidth)
			{
				continue;
			}

			child.setOriginalX(entryWidth);
			child.revalidate();
		}
	}

	/** Puts one part of an entry where the game would put it at this width. */
	private void placePart(Widget child, int base, int entryWidth)
	{
		int x = base + offsetFor(child, entryWidth);
		int width = widthFor(child, entryWidth);
		boolean changed = false;

		if (x != child.getOriginalX())
		{
			child.setOriginalX(x);
			changed = true;
		}

		if (width > 0 && width != child.getOriginalWidth())
		{
			child.setOriginalWidth(width);
			changed = true;
		}

		if (changed)
		{
			child.revalidate();
		}
	}


	/**
	 * Whether this child is part of the given entry rather than something
	 * drawn between entries. By its y, which is never written here.
	 */
	private boolean partOfEntry(Widget child, int[] entry)
	{
		return child.getOriginalY() >= entry[3]
			&& child.getOriginalY() < entry[3] + BankLayout.ROW_PITCH;
	}

	private enum Part
	{
		BLOCK, ICON, TEXT, HEART
	}

	private Part partOf(Widget child)
	{
		if (child.getType() != WidgetType.GRAPHIC)
		{
			return Part.TEXT;
		}

		if (child.getOriginalWidth() > BankLayout.ITEM_WIDTH)
		{
			return Part.BLOCK;
		}

		return child.getOriginalWidth() == BankLayout.ITEM_WIDTH ? Part.ICON : Part.HEART;
	}

	private boolean isEntryBackground(Widget child)
	{
		return partOf(child) == Part.BLOCK;
	}

	private boolean isFavouriteHeart(Widget child)
	{
		return partOf(child) == Part.HEART;
	}

	/** Where in its entry a part belongs, once the entry starts at zero. */
	/**
	 * Whether this is one of the upright rules the game draws between the
	 * columns: a hairline that runs the height of a section rather than of a row.
	 */
	private boolean isColumnDivider(Widget child)
	{
		return child.getOriginalWidth() <= DIVIDER_WIDTH
			&& child.getOriginalHeight() > BankLayout.ROW_PITCH;
	}

	/** Width the game gives a part of an entry, or -1 for one it sizes itself. */
	private int widthFor(Widget child, int entryWidth)
	{
		switch (partOf(child))
		{
			case ICON:
			case HEART:
				return -1;

			default:
				return entryWidth;
		}
	}

	private int offsetFor(Widget child, int entryWidth)
	{
		switch (partOf(child))
		{
			case BLOCK:
				return 0;

			case ICON:
				return potionIconOffset;

			case HEART:
				// The one part the game holds against the entry right edge.
				return entryWidth - potionHeartInset;

			default:
				return potionTextOffset;
		}
	}


	/** The offset most entries put {@code part} at, or 0 if none agree. */
	private int commonOffset(Widget[] children, List<int[]> entries, Part part)
	{
		Map<Integer, Integer> counts = new HashMap<>();

		for (int[] entry : entries)
		{
			for (int i = entry[0]; i < entry[1]; i++)
			{
				Widget child = children[i];
				if (child == null || child.isSelfHidden()
					|| child.getOriginalHeight() > BankLayout.ROW_PITCH
					|| !partOfEntry(child, entry)
					|| partOf(child) != part)
				{
					continue;
				}

				counts.merge(child.getOriginalX() - entry[2], 1, Integer::sum);
			}
		}

		int best = 0;
		int seen = 0;

		for (Map.Entry<Integer, Integer> offset : counts.entrySet())
		{
			if (offset.getValue() > seen && offset.getKey() >= 0)
			{
				seen = offset.getValue();
				best = offset.getKey();
			}
		}

		return best;
	}

	/** Gap between the two entries of a row, or 0 when no row holds two. */
	/**
	 * Repositions every visible item using the same formula the game script
	 * uses, then resizes the scroll region to match and rebuilds the
	 * scrollbar.
	 */
	private void layoutItems(Widget items, int columns, int containerWidth)
	{
		Widget[] children = items.getDynamicChildren();
		if (children == null)
		{
			return;
		}

		List<Widget> visible = new ArrayList<>();
		for (Widget child : children)
		{
			if (child != null && !child.isSelfHidden())
			{
				visible.add(child);
			}
		}

		int count = visible.size();
		int[] xs = new int[count];
		int[] ys = new int[count];
		int[] itemIds = new int[count];
		int[] heights = new int[count];

		for (int i = 0; i < count; i++)
		{
			Widget child = visible.get(i);
			xs[i] = child.getOriginalX();
			ys[i] = child.getOriginalY();

			// Read straight off the widget. savedSize caches by widget id, and every
			// dynamic child of the container shares its parent's id, so all 1438 of
			// them resolved to one cached entry and were classified alike.
			itemIds[i] = child.getItemId();
			heights[i] = child.getOriginalHeight();
		}

		BankGrid.Plan plan = BankGrid.plan(xs, ys, itemIds, heights, columns);
		int padding = BankLayout.paddingFor(containerWidth, columns);

		// The game's own separator width, 374 at the stock container width.
		int ruleWidth = containerWidth - BankLayout.START_X - BankLayout.RIGHT_INSET;

		for (BankGrid.Cell cell : plan.getCells())
		{
			Widget child = visible.get(cell.getIndex());
			child.setOriginalY(cell.getY());

			switch (cell.getKind())
			{
				case RULE:
					child.setOriginalX(BankLayout.START_X);
					child.setOriginalWidth(ruleWidth);
					break;

				case FILLER:
					// Covers whatever cells are spare at the end of the row. A row
					// that comes out full leaves none, so the block collapses.
					child.setOriginalX(BankLayout.itemX(cell.getColumn(), padding));
					child.setOriginalWidth(cell.getSpan() == 0
						? 0
						: cell.getSpan() * (BankLayout.ITEM_WIDTH + padding) - padding);
					break;

				default:
					child.setOriginalX(BankLayout.itemX(cell.getColumn(), padding));
					break;
			}

			child.revalidate();
		}

		// The size check runs before the game has put any items in, when the plan is
		// about a row tall. Rebuilding the scrollbar to that clamps the scroll
		// position to the top, and the game saves it as where the bank was left.
		if (plan.hasItems())
		{
			applyScroll(items, plan.getHeight() + BankLayout.SCROLL_PADDING);
		}
	}

	/**
	 * Repositions a built-in Bank Tags layout by widget index, since Bank Tags
	 * keys drag-and-drop and layout saving on child index rather than coordinates.
	 */
	private void layoutTagItems(Widget items, int columns, int containerWidth, boolean rightAlign)
	{
		Widget[] children = items.getDynamicChildren();
		if (children == null)
		{
			return;
		}

		int layoutColumns = rightAlign ? BankLayout.VANILLA_COLUMNS : columns;
		int padding = BankLayout.paddingFor(containerWidth, columns);
		int last = -1;
		boolean moved = false;

		for (int i = 0; i < children.length; i++)
		{
			Widget child = children[i];
			if (child == null)
			{
				continue;
			}
			if (child.getOriginalHeight() < ITEM_CELL_HEIGHT)
			{
				break;
			}
			if (child.isSelfHidden())
			{
				continue;
			}

			if (child.getItemId() != BankGrid.NO_ITEM)
			{
				last = i;
			}

			int x = rightAlign
				? BankLayout.rightAlignedItemX(i, columns, padding)
				: BankLayout.itemX(i % columns, padding);
			int y = BankLayout.itemY(i / layoutColumns);
			if (child.getOriginalX() != x || child.getOriginalY() != y)
			{
				child.setOriginalX(x);
				child.setOriginalY(y);
				child.revalidate();
				moved = true;
			}
		}

		// As in layoutItems: with no items placed yet, resizing the scroll region
		// would lose the scroll position the bank was left at.
		if (moved && last >= 0)
		{
			int rows = BankLayout.rowsFor(last + 1, layoutColumns);
			applyScroll(items, BankLayout.scrollHeightFor(rows));
		}
	}

	/**
	 * Sets the scroll region and asks the game to rebuild the scrollbar so
	 * the thumb matches the new content height. The scrollbar rebuild has to
	 * be deferred.
	 */
	private void applyScroll(Widget items, int scrollHeight)
	{
		items.setScrollHeight(scrollHeight);
		items.revalidateScroll();

		clientThread.invokeLater(this::rebuildScrollbar);
	}

	private void rebuildScrollbar()
	{
		Widget items = client.getWidget(InterfaceID.Bankmain.ITEMS);
		Widget scrollbar = client.getWidget(InterfaceID.Bankmain.SCROLLBAR);
		if (items == null || scrollbar == null || items.isHidden())
		{
			return;
		}

		// Read now rather than when this was queued: the bank may have been built
		// again in between, and a stale height would clamp the position wrongly.
		int maxScroll = Math.max(0, items.getScrollHeight() - items.getHeight());
		int scrollY = Math.min(items.getScrollY(), maxScroll);

		client.runScript(ScriptID.UPDATE_SCROLLBAR,
			InterfaceID.Bankmain.SCROLLBAR,
			InterfaceID.Bankmain.ITEMS,
			scrollY);
	}

	/** Puts every resized ancestor back to its untouched size. */
	private void restoreAncestors()
	{
		for (Widget node : resizedAncestors)
		{
			WidgetSize size = originalWidths.get(node.getId());
			if (size == null)
			{
				continue;
			}

			node.setWidthMode(WidgetSizeMode.ABSOLUTE);
			node.setOriginalWidth(size.renderedWidth);
			node.setHeightMode(WidgetSizeMode.ABSOLUTE);
			node.setOriginalHeight(size.renderedHeight);
			node.revalidate();
		}

		resizedAncestors.clear();
	}

	/** Forgets everything cached about the current bank interface. */
	private void resetState()
	{
		originalWidths.clear();
		resizedAncestors.clear();
		vanillaSettingsRows = null;
		itemsLaidOut = false;
		tagItemsLaidOut = false;
		rowsCapped = false;
		naturalItems = null;
		naturalBar = null;
		rowDivider = null;
		reportedBoxed = false;
		reportedUnframed = false;
		appliedRootWidth = -1;
		appliedPlayAreaHeight = -1;
		room = null;
		modified = false;
		latchedColumns = -1;
		appliedColumns = -1;
		appliedWidenTagLayouts = false;
		appliedInventorySetupsAlignment = null;
		appliedCanvasWidth = -1;
		appliedCanvasHeight = -1;
	}

	/** Size the widget had before this plugin first touched it, captured once. */
	private WidgetSize savedSize(Widget widget)
	{
		return originalWidths.computeIfAbsent(widget.getId(), id -> new WidgetSize(widget));
	}

	/** Rendered width before this plugin touched the widget. */
	private int originalWidthOf(Widget widget)
	{
		return savedSize(widget).renderedWidth;
	}

	private void setWidth(Widget widget, int width)
	{
		originalWidthOf(widget);
		widget.setOriginalWidth(width);
		widget.revalidate();
	}
}
