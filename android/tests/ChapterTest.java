package io.github.soslan5000.listpdf;

import java.util.*;

public final class ChapterTest {
    public static void main(String[] args){
        Chapters printed=new Chapters(128);
        printed.inspect(2,Arrays.asList("Оглавление","Глава 1. Начало ... 9","Тема 1. Основы 12","Глава 2. Дальше 24"));
        printed.inspect(4,Arrays.asList("3 Заголовок","Первые строки"));
        printed.inspect(5,Arrays.asList("Заголовок 4","Продолжение"));
        List<Chapters.Entry> result=printed.result();
        if(result.size()!=3||result.get(0).page!=10||result.get(1).depth!=1||result.get(2).page!=25)
            throw new AssertionError("Printed page shift or nesting");
        Chapters plain=new Chapters(30);
        plain.inspect(2,Arrays.asList("Chapter 1. Introduction","Text"));
        plain.inspect(3,Arrays.asList("Chapter 1. Introduction","Repeated header"));
        plain.inspect(13,Arrays.asList("Chapter 2. Example","Text"));
        if(plain.result().size()!=2||plain.result().get(1).page!=13)
            throw new AssertionError("Repeated heading");
        System.out.println("Chapter tests passed");
    }
}
