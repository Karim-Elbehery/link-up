package edu.guc.messaging.desktop;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

// JavaFX window: login screen, then chats on the left and messages in the middle
public class ChatApp extends Application {

    // one line in a chat log
    private static class Line {
        String msgId;
        String text;
        boolean mine;
        boolean sending;

        Line(String msgId, String text, boolean mine, boolean sending) {
            this.msgId = msgId;
            this.text = text;
            this.mine = mine;
            this.sending = sending;
        }
    }

    private Stage stage;
    private ChatClient client;

    private final Map<String, List<Line>> chats = new LinkedHashMap<>(); // peer and its lines
    private final Map<String, Integer> unread = new HashMap<>();
    private String currentPeer = null;

    // chat screen controls
    private Label status;
    private VBox convBox;
    private Label peerTitle;
    private VBox messagesBox;
    private ScrollPane messagesScroll;
    private TextArea input;

    public static void main(String[] args) {
        launch(args);
    }

    @Override
    public void start(Stage stage) {
        this.stage = stage;
        stage.setTitle("CSEN 503 Messenger (desktop)");
        stage.setScene(loginScene());
        stage.setOnCloseRequest(e -> {
            if (client != null) client.stop();
            Platform.exit();
        });
        stage.show();
    }

    // login screen
    private Scene loginScene() {
        TextField hostField = new TextField("localhost");
        TextField portField = new TextField("8080");
        TextField userField = new TextField();
        PasswordField passField = new PasswordField();
        PasswordField phraseField = new PasswordField();
        phraseField.setPromptText("empty = no encryption");
        Label error = new Label();
        error.setStyle("-fx-text-fill: #d70015;");

        Button loginBtn = new Button("Login");
        Button registerBtn = new Button("Register");
        loginBtn.setDefaultButton(true);

        GridPane grid = new GridPane();
        grid.setHgap(8);
        grid.setVgap(8);
        grid.setPadding(new Insets(20));
        grid.addRow(0, new Label("Server IP"), hostField);
        grid.addRow(1, new Label("Port"), portField);
        grid.addRow(2, new Label("Username"), userField);
        grid.addRow(3, new Label("Password"), passField);
        grid.addRow(4, new Label("Passphrase"), phraseField);
        grid.addRow(5, new Label(""), new HBox(8, loginBtn, registerBtn));
        grid.add(error, 0, 6, 2, 1);

        loginBtn.setOnAction(e -> doLogin(false, hostField, portField, userField, passField, phraseField, error));
        registerBtn.setOnAction(e -> doLogin(true, hostField, portField, userField, passField, phraseField, error));

        Label title = new Label("Messenger");
        title.setStyle("-fx-font-size: 22px; -fx-font-weight: bold;");
        VBox root = new VBox(10, title, grid);
        root.setPadding(new Insets(20));
        return new Scene(root, 420, 380);
    }

    private void doLogin(boolean register, TextField hostField, TextField portField, TextField userField,
            PasswordField passField, PasswordField phraseField, Label error) {
        final String host = hostField.getText().trim();
        final String user = userField.getText().trim();
        final String pass = passField.getText();
        final String phrase = phraseField.getText();
        final int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
        } catch (NumberFormatException ex) {
            error.setText("port must be a number");
            return;
        }
        if (host.isEmpty() || user.isEmpty() || pass.isEmpty()) {
            error.setText("fill in server, username and password");
            return;
        }
        if (user.contains("|")) {
            error.setText("username cannot contain |");
            return;
        }
        error.setText("please wait...");

        final ChatClient c = new ChatClient(host, port, makeListener());
        // HTTP must not run on the JavaFX thread or the window freezes
        Thread t = new Thread(() -> {
            try {
                if (register) c.register(user, pass);
                c.login(user, pass);
                Platform.runLater(() -> {
                    client = c;
                    stage.setScene(chatScene());
                    stage.setTitle("Messenger - " + user);
                    client.start(phrase);
                });
            } catch (IOException ex) {
                String msg = ex.getMessage() == null ? "cannot reach the server" : ex.getMessage();
                Platform.runLater(() -> error.setText(msg));
            }
        });
        t.setDaemon(true);
        t.start();
    }

    // chat screen
    private Scene chatScene() {
        status = new Label("connecting...");
        status.setStyle("-fx-text-fill: #666;");
        Button latencyBtn = new Button("Latency");
        latencyBtn.setOnAction(e -> showLatency());
        Button logoutBtn = new Button("Logout");
        logoutBtn.setOnAction(e -> logout());
        HBox top = new HBox(10, status, latencyBtn, logoutBtn);
        HBox.setHgrow(status, Priority.ALWAYS);
        status.setMaxWidth(Double.MAX_VALUE);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(8));

        // left side: conversations + new chat
        convBox = new VBox(4);
        TextField newPeer = new TextField();
        newPeer.setPromptText("username");
        Button openBtn = new Button("Open");
        openBtn.setOnAction(e -> {
            String peer = newPeer.getText().trim();
            if (!peer.isEmpty() && !peer.contains("|")) {
                newPeer.clear();
                openChat(peer);
            }
        });
        newPeer.setOnAction(e -> openBtn.fire());
        ScrollPane convScroll = new ScrollPane(convBox);
        convScroll.setFitToWidth(true);
        VBox.setVgrow(convScroll, Priority.ALWAYS);
        VBox left = new VBox(6, new Label("Chats"), convScroll, new Label("New chat:"), new HBox(4, newPeer, openBtn));
        left.setPadding(new Insets(8));
        left.setPrefWidth(200);

        // center: messages of the open chat
        peerTitle = new Label("pick a chat");
        peerTitle.setStyle("-fx-font-weight: bold;");
        messagesBox = new VBox(6);
        messagesBox.setPadding(new Insets(8));
        messagesScroll = new ScrollPane(messagesBox);
        messagesScroll.setFitToWidth(true);
        VBox.setVgrow(messagesScroll, Priority.ALWAYS);

        input = new TextArea();
        input.setPrefRowCount(2);
        input.setWrapText(true);
        HBox.setHgrow(input, Priority.ALWAYS);
        Button sendBtn = new Button("Send");
        sendBtn.setPrefHeight(50);
        sendBtn.setOnAction(e -> sendTyped());
        // Enter = send, Shift+Enter = new line (same as the phone page)
        input.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ENTER) {
                e.consume();
                if (e.isShiftDown()) input.insertText(input.getCaretPosition(), "\n");
                else sendTyped();
            }
        });
        HBox bottom = new HBox(6, input, sendBtn);

        VBox center = new VBox(6, peerTitle, messagesScroll, bottom);
        center.setPadding(new Insets(8));

        BorderPane root = new BorderPane();
        root.setTop(top);
        root.setLeft(left);
        root.setCenter(center);
        renderConvs();
        return new Scene(root, 760, 520);
    }

    private void sendTyped() {
        String text = input.getText();
        if (text.trim().isEmpty() || currentPeer == null) return;
        String id = client.sendChat(currentPeer, text);
        addLine(currentPeer, new Line(id, text, true, true));
        input.clear();
    }

    private void showLatency() {
        Alert a = new Alert(Alert.AlertType.INFORMATION, client.latencyReport());
        a.setHeaderText("Latency");
        a.showAndWait();
    }

    private void logout() {
        client.stop();
        client = null;
        chats.clear();
        unread.clear();
        currentPeer = null;
        stage.setTitle("CSEN 503 Messenger (desktop)");
        stage.setScene(loginScene());
    }

    private ChatClient.Listener makeListener() {
        // called from the network thread, so use runLater for the UI
        return new ChatClient.Listener() {
            public void onStatus(String text) {
                Platform.runLater(() -> {
                    if (status != null) status.setText(text);
                });
            }

            public void onChat(String peer, String msgId, String text, boolean mine) {
                Platform.runLater(() -> addLine(peer, new Line(msgId, text, mine, false)));
            }

            public void onAck(String msgId) {
                Platform.runLater(() -> markSent(msgId));
            }

            public void onError(String reason) {
                Platform.runLater(() -> {
                    if (status != null) status.setText("server error: " + reason);
                });
            }
        };
    }

    private void addLine(String peer, Line line) {
        if (!chats.containsKey(peer)) chats.put(peer, new ArrayList<>());
        chats.get(peer).add(line);
        if (peer.equals(currentPeer)) {
            renderMessages();
        } else if (!line.mine) {
            Integer n = unread.get(peer);
            unread.put(peer, n == null ? 1 : n + 1);
        }
        renderConvs();
    }

    private void markSent(String msgId) {
        for (Map.Entry<String, List<Line>> e : chats.entrySet()) {
            for (Line l : e.getValue()) {
                if (l.msgId.equals(msgId)) {
                    l.sending = false;
                    if (e.getKey().equals(currentPeer)) renderMessages();
                    return;
                }
            }
        }
    }

    private void openChat(String peer) {
        currentPeer = peer;
        unread.put(peer, 0);
        if (!chats.containsKey(peer)) chats.put(peer, new ArrayList<>());
        peerTitle.setText("Chat with " + peer);
        renderMessages();
        renderConvs();
    }

    private void renderConvs() {
        convBox.getChildren().clear();
        for (String peer : chats.keySet()) {
            Integer n = unread.get(peer);
            Button b = new Button(n != null && n > 0 ? peer + "  (" + n + ")" : peer);
            b.setMaxWidth(Double.MAX_VALUE);
            b.setAlignment(Pos.CENTER_LEFT);
            if (peer.equals(currentPeer)) b.setStyle("-fx-base: #0a84ff;");
            b.setOnAction(e -> openChat(peer));
            convBox.getChildren().add(b);
        }
    }

    private void renderMessages() {
        messagesBox.getChildren().clear();
        List<Line> lines = chats.get(currentPeer);
        if (lines == null) return;
        for (Line l : lines) {
            Label bubble = new Label(l.sending ? l.text + "\nsending..." : l.text);
            bubble.setWrapText(true);
            bubble.setMaxWidth(380);
            bubble.setPadding(new Insets(6, 10, 6, 10));
            if (l.mine) {
                bubble.setStyle("-fx-background-color: #0a84ff; -fx-text-fill: white; -fx-background-radius: 12;");
            } else {
                bubble.setStyle("-fx-background-color: #e5e5ea; -fx-background-radius: 12;");
            }
            HBox row = new HBox(bubble);
            row.setAlignment(l.mine ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
            messagesBox.getChildren().add(row);
        }
        // scroll to the newest message after the layout is done
        Platform.runLater(() -> messagesScroll.setVvalue(1.0));
    }
}
