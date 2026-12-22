package com.majstr.backend.service.ai;

import com.majstr.backend.security.UserPrincipal;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

/**
 * Whose bill a model call goes on (iteration-assistant-1-ai-calls). A request the master makes needs nothing:
 * the signed-in master is read from the security context. A call made for someone who is not signed in — the
 * client's portal, the bot, a background job — opens a context naming the owner:
 * <pre>try (var ignored = AiCallContext.open(ownerId, projectId, Actor.CLIENT)) { … }</pre>
 * The context is per thread and restored on close, so a nested call cannot leak into the next request.
 */
public final class AiCallContext {

    public enum Actor { MASTER, CLIENT, BOT, SYSTEM }

    public record Caller(UUID userId, UUID projectId, Actor actor) {}

    private static final ThreadLocal<Caller> CURRENT = new ThreadLocal<>();

    private AiCallContext() {
    }

    public static Scope open(UUID userId, UUID projectId, Actor actor) {
        Caller previous = CURRENT.get();
        CURRENT.set(new Caller(userId, projectId, actor));
        return () -> {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        };
    }

    /** The open context; else the signed-in master; else nobody (still recorded, as SYSTEM). */
    public static Caller current() {
        Caller open = CURRENT.get();
        if (open != null) return open;
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal principal) {
            return new Caller(principal.id(), null, Actor.MASTER);
        }
        return new Caller(null, null, Actor.SYSTEM);
    }

    /** A context that closes without a checked exception. */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
