package org.telegram.ui;
public class LocalJournalTest {
    private static int n;
    private static void check(boolean ok){if(!ok)throw new AssertionError(n);n++;}
    public static void main(String[] args) {
        LocalJournal chat=new LocalJournal(),other=new LocalJournal();
        chat.observe(1,"before");
        chat.enable();
        chat.delete(1);
        check(chat.details(1).isEmpty());
        chat.observe(1,"initial");
        chat.observe(1,"initial");
        check(chat.entries(false).isEmpty());
        chat.observe(1,"changed");
        check(chat.entries(false).size()==1 && chat.details(1).equals("changed\n\n↓\n\ninitial"));
        chat.delete(1);chat.observe(1,"late");
        check(chat.title(1,"deleted","edited").contains("deleted") && !chat.details(1).contains("late"));
        check(other.details(1).isEmpty());
        check(chat.mark(1,true,"memo") && chat.entries(true).size()==1 && chat.details(1).contains("memo"));
        check(!chat.mark(1,true,"a".repeat(301)));
        chat.forget(1);
        check(chat.details(1).isEmpty());
        chat.observe(2,"a".repeat(4097));chat.observe(0,"id");
        check(chat.details(2).isEmpty() && chat.details(0).isEmpty());
        for(int i=0;i<6;i++)chat.observe(2,"v"+i);
        check(!chat.details(2).contains("v1") && chat.details(2).contains("v2"));
        for(int i=3;i<131;i++)chat.observe(i,"x");
        check(chat.details(2).isEmpty() && !chat.details(130).isEmpty());
        chat.clear();chat.observe(130,"late");
        check(!chat.enabled() && chat.details(130).isEmpty());
        chat.enable();
        chat.observe(3,"Редакция первая");
        chat.observe(3,"Теперь вторая");
        chat.observe(4,"Не помечено");
        chat.observe(5,"Текст");
        chat.mark(5,false,"Проверить ЗАВТРА");
        check(chat.find(LocalJournal.ALL,"не помечено").isEmpty());
        check(chat.find(LocalJournal.EDITED," ПЕРВАЯ ").equals(java.util.List.of(3L)));
        check(chat.find(LocalJournal.MARKS,"завтра").equals(java.util.List.of(5L)));
        check(chat.find(LocalJournal.DELETED,"").isEmpty());
        check(!chat.canJump(3) && chat.canJump(5));
        chat.mark(3,true,"");
        check(chat.canJump(3));
        chat.delete(3);
        check(!chat.canJump(3));
        check(chat.find(LocalJournal.DELETED,"теперь").equals(java.util.List.of(3L)));
        check(chat.find(LocalJournal.EDITED,"").equals(java.util.List.of(3L)));
        check(chat.find(LocalJournal.ORIGINALS,"").equals(java.util.List.of(5L)));
        check(chat.find(100,"").isEmpty());
        chat.forget(5);
        check(!chat.canJump(5) && chat.find(LocalJournal.ALL,"завтра").isEmpty());
        chat.clear();
        check(chat.find(LocalJournal.ALL,"").isEmpty());
        System.out.println(n+" local history checks passed");
    }
}
