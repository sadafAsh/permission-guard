package permissionguard;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares that a method, and everything it calls, performs no write operation. On a class it
 * applies to every method declared in that class. It is not inherited by overriding methods.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface ReadOnly {

    /**
     * The sources the method may use. Any use of a source that is not listed is blocked, reads
     * included: {@code sources = Source.DATABASE} allows JDBC but no files, LDAP, HTTP or sockets.
     */
    Source[] sources() default Source.ANY;
}
