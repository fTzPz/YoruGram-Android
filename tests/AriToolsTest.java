package org.telegram.ui;

import java.util.Arrays;
import java.security.GeneralSecurityException;

public class AriToolsTest {
    private static int n;
    private static void check(boolean ok) {
        n++;
        if (!ok) throw new AssertionError("case " + n);
    }
    public static void main(String[] args) throws Exception {
        check(AriEmergency.risk("Я с\u200bолью твой адрес"));
        check(AriEmergency.risk("Pay me or I will publish the photos"));
        check(!AriEmergency.risk("Update your address"));
        check(!AriEmergency.risk("x".repeat(4001)));
        LocalJournal journal = new LocalJournal();
        journal.enable();
        journal.observe(57, "Договор t.me/owner @Test");
        journal.mark(57, true, "Встреча в пятницу");
        journal.observe(73, "Я солью твой адрес");
        check(journal.find(0, "is:link id:57 @test note:ВСТРЕЧА").equals(java.util.List.of(57L)));
        check(journal.find(0, "id:57 note:договор").isEmpty());
        check(journal.find(0, "is:risk").equals(java.util.List.of(73L)));
        check(journal.find(0, "is:marked id:73").isEmpty());
        check(Arrays.equals(AriQuality.dimensions(7680,4320,3840), new int[]{3840,2160}));
        check(Arrays.equals(AriQuality.dimensions(1080,1920,1280), new int[]{720,1280}));
        check(Arrays.equals(AriQuality.dimensions(1279,713,1920), new int[]{1279,713}));
        check(Arrays.equals(AriQuality.levels(7680,4320,(w,h)->w<=3840), new int[]{480,854,1280,1920,2560,3840}));
        check(AriQuality.levels(7680,4320,(w,h)->true)[6]==7680);
        AriPalette palette = new AriPalette(AriPalette.DEFAULT);
        check(palette.serialize().equals(AriPalette.DEFAULT));
        check(palette.android().contains("chat_outBubble="+palette.bubble+"\n"));
        check(AriPalette.ink(0xffffffff)==0xff000000 && AriPalette.ink(0xff000000)==0xffffffff);
        for (String invalid : new String[]{AriPalette.DEFAULT+"x", AriPalette.DEFAULT.replace('#','/'),
                AriPalette.DEFAULT.replace("ARI1","ARI2"), "file:///data", "javascript:void(0)"}) {
            try { new AriPalette(invalid); throw new AssertionError(); }
            catch (IllegalArgumentException expected) {check(true);}
        }
        check(journal.find(LocalJournal.SEARCH,"адрес id:73").equals(java.util.List.of(73L)));
        for (int i=0; i<10; i++) journal.rememberSearch("word"+i);
        journal.rememberSearch("word4");
        check(journal.searches().length==8 && journal.searches()[0].equals("word4"));
        journal.clearSearches();
        check(journal.searches().length==0);
        journal.rememberSearch("local");
        journal.clear();
        check(journal.searches().length==0);
        char[] pass = "test fixture phrase 67".toCharArray();
        String text = "Заметка 𐍈";
        byte[] file = AriVault.seal(text, pass);
        check(!Arrays.equals(file, AriVault.seal(text, pass)));
        check(text.equals(AriVault.open(file, pass)));
        file[file.length-1] ^= 1;
        try { AriVault.open(file,pass); throw new AssertionError(); } catch (GeneralSecurityException expected) {check(true);}
        try { AriVault.seal(text,"bad".toCharArray()); throw new AssertionError(); } catch (GeneralSecurityException expected) {check(true);}
        System.out.println(n + " AriSearch, Emergency, AriQuality, AriThemes and AriVault checks passed");
    }
}
