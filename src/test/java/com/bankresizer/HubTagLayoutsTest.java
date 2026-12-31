package com.bankresizer;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class HubTagLayoutsTest
{
	@Test
	public void onlyOrdinaryTagsCanBeArranged()
	{
		assertTrue(HubTagLayouts.canArrange("zulrah"));
		assertFalse(HubTagLayouts.canArrange(null));
		assertFalse(HubTagLayouts.canArrange("tagtabs"));
		assertFalse(HubTagLayouts.canArrange("_invsetup_zulrah"));
	}

	@Test
	public void savedLayoutIsEnabledUnlessTurnedOff()
	{
		assertTrue(HubTagLayouts.isEnabled("4151:0,11840:1", false));
		assertTrue(HubTagLayouts.isEnabled("", false));
		assertFalse(HubTagLayouts.isEnabled("DISABLED", false));
		assertFalse(HubTagLayouts.isEnabled("DISABLED", true));
	}

	@Test
	public void tagWithoutLayoutFollowsTheDefault()
	{
		assertTrue(HubTagLayouts.isEnabled(null, true));
		assertFalse(HubTagLayouts.isEnabled(null, false));
	}
}
