package com.proxipay.backend.security;

import java.util.UUID;

public record TerminalPrincipal(
        UUID databaseId,
        String terminalId,
        String name
) {
}
