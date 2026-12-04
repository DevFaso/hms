package com.example.hms.service;

import java.util.UUID;

/** A committed chat can wake the recipient's app without exposing the chat contents. */
public record PatientChatPush(UUID recipientId, UUID senderId) {}
