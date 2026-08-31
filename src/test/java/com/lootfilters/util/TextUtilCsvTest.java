package com.lootfilters.util;

import org.junit.Test;

import static com.lootfilters.util.TextUtil.setCsv;
import static com.lootfilters.util.TextUtil.toggleCsv;
import static com.lootfilters.util.TextUtil.unsetCsv;
import static org.junit.Assert.assertEquals;

public class TextUtilCsvTest {
    @Test
    public void setsIntoAnEmptyList() {
        assertEquals("bones", setCsv("", "bones"));
    }

    /**
     * The first entry has to normalize like every later one. An early-return for the empty case skipped the
     * lowercasing, so a list would read "Bones,coins" depending only on insertion order.
     */
    @Test
    public void normalizesTheFirstEntryToo() {
        assertEquals("bones", setCsv("", "Bones"));
        assertEquals("dwarf multicannon", setCsv("", "  Dwarf Multicannon  "));
    }

    @Test
    public void appendsAndLowercases() {
        assertEquals("bones,coins", setCsv("bones", "Coins"));
    }

    @Test
    public void doesNotDuplicate() {
        assertEquals("bones", setCsv("bones", "Bones"));
    }

    /**
     * A hand-typed list is written "a, b". Without trimming, the padded entry survives distinct() and, worse,
     * survives removal - leaving an entry the right-click toggle can never take back out.
     */
    @Test
    public void paddedEntriesAreRemovable() {
        assertEquals("bones", unsetCsv("bones, coins", "coins"));
        assertEquals("bones", unsetCsv("bones ,  coins ", "Coins"));
    }

    @Test
    public void paddedEntriesDoNotDuplicate() {
        assertEquals("bones,coins", setCsv("bones,  coins ", "Coins"));
    }

    @Test
    public void togglesOffAPaddedEntry() {
        assertEquals("bones", toggleCsv("bones,  coins", "coins"));
    }

    @Test
    public void togglesOnWhenAbsent() {
        assertEquals("bones,coins", toggleCsv("bones", "Coins"));
    }

    @Test
    public void unsetOnEmptyIsEmpty() {
        assertEquals("", unsetCsv("", "coins"));
    }
}
