package com.bankresizer;

import javax.annotation.Nullable;

/**
 * Recognises a tag arranged by the Plugin Hub's Bank Tag Layouts, which keeps
 * layouts of its own and which {@code BankTagsService} knows nothing about.
 */
final class HubTagLayouts
{
	static final String PLUGIN_NAME = "Bank Tag Layouts";
	static final String GROUP = "banktaglayouts";
	static final String LAYOUT_KEY_PREFIX = "layout_";
	static final String ON_BY_DEFAULT_KEY = "layoutEnabledByDefault";

	/** Saved in place of a layout the player has turned off. */
	private static final String DISABLED = "DISABLED";

	/** What Bank Tags calls the tab listing every tag, which has no layout. */
	private static final String TAB_LIST_TAG = "tagtabs";

	private HubTagLayouts()
	{
	}

	/** Whether {@code tag} could have a layout there. Inventory Setups' tags never do. */
	static boolean canArrange(@Nullable String tag)
	{
		return tag != null
			&& !tag.equals(TAB_LIST_TAG)
			&& !tag.startsWith(BankResizerPlugin.INVENTORY_SETUPS_TAG_PREFIX);
	}

	/**
	 * @param savedLayout the layout saved for the tag, or null if there is none
	 * @param onByDefault whether tags without a saved layout are given one
	 */
	static boolean isEnabled(@Nullable String savedLayout, boolean onByDefault)
	{
		return savedLayout == null ? onByDefault : !savedLayout.equals(DISABLED);
	}
}
