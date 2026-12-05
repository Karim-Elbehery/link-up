package edu.guc.messaging.protocol;

/** Kinds of messages both protocols can carry. Extend as the protocol evolves. */
public enum MessageType {
    HELLO, // client -> server: "I am <from>" (body = login token once auth is on)
    CHAT, // a chat message from one user to another
    ACK, // acknowledgement: "I received msgId"
    SYNC, // client -> server: "send me everything after seq N" (body = last seen seq)
    PING, // heartbeat: client sends every ~3 s, server echoes it back
    ERROR, // server -> client: something went wrong (body = reason)
}
