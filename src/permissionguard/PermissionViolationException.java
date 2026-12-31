package permissionguard;

/**
 * Thrown before a write that {@link ReadOnly} forbids, or an access that {@link AllowOnly} or
 * {@link ApplicationAllows} does not grant.
 */
public final class PermissionViolationException extends RuntimeException {

    PermissionViolationException(String message) {
        super(message);
    }
}
