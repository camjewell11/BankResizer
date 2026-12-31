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
