package com.zhaojq.widget;

import javafx.application.Application;

public class Launcher {
    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("--scan")) {
            try (Scanner scanner = new Scanner()) {
                for (Device d : scanner.scan()) {
                    System.out.println(d.type() + " | " + d.name() + " | " + d.status());
                }
            }
            return;
        }
        if (args.length > 0 && args[0].equals("--audio")) {
            try (Audio audio = new Audio()) {
                for (int flow = 0; flow < 2; flow++) {
                    for (var endpoint : audio.list(flow)) {
                        System.out.println((flow == 0 ? "播放 " : "录音 ") + endpoint + audio.access(endpoint, null, null));
                    }
                }
            }
            return;
        }
        Application.launch(Widget.class, args);
    }
}

