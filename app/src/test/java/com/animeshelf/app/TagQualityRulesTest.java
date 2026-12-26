package com.animeshelf.app;

import org.junit.Test;

import static org.junit.Assert.*;

public class TagQualityRulesTest {
    private static String strict(String s) { return TagQualityRules.folded(s,false); }
    private static String loose(String s) { return TagQualityRules.loose(strict(s)); }

    @Test public void keepsOriginalScriptsAndQualifiersWhileComparingFormatting() {
        assertEquals(strict("Café"),strict("Caf\u0065\u0301"));
        assertEquals(strict("Blue Hair"),strict("   BLUE\t\u00A0Hair\u3000"));
        assertNotEquals(strict("blue_hair"),strict("Blue Hair"));
        assertEquals(loose("ｂｌｕｅ＿Ｈａｉｒ"),loose("Blue Hair"));
        assertEquals("i",strict("I"));
        for (String[] pair:new String[][]{
                {"saber_(fate)","saber_(other)"},{"artist:xxx","xxx"},{"c-xxx","xxx"},
                {"light_blue_hair","blue_hair"},{"blue_hair","蓝发"},{"1girl","2girls"},
                {"2025","2026"},{"①","1"},{"カナ","ｶﾅ"},{"作品 ２","作品 ３"}
        }) assertNotEquals(loose(pair[0]),loose(pair[1]));
    }

    @Test public void invisibleMarksAreDiagnosedWithoutRemovingGraphemeComponents() {
        assertTrue(TagQualityRules.format(" \t ").contains("第 2 个"));
        assertTrue(TagQualityRules.format("蓝  发").contains("第 3 个"));
        assertTrue(TagQualityRules.format("蓝\n发").contains("换行"));
        assertTrue(TagQualityRules.format("😀\u200B星").contains("第 2 个"));
        assertEquals("",TagQualityRules.format("e\u0301 👩\u200D🎨 ️☁\uFE0F"));
        assertNotEquals(strict("👩\u200D🎨"),strict("👩🎨"));
        assertNotEquals(strict("☁\uFE0F"),strict("☁"));
        assertEquals("",TagQualityRules.format("e\u0301"));
        assertEquals("名称仅含空白",TagQualityRules.format(" \u3000"));
        assertEquals("Aa_Bb (Fate)",TagQualityRules.suggestion("  Aa_Bb  \n (Fate)  "));
        assertEquals("",TagQualityRules.suggestion("A\u200BB"));
    }
}
