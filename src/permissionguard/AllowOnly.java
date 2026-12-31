package permissionguard;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The only kinds of access that a method, and everything it calls, may use. It can only narrow
 * what the application, the class and the callers allow. On a class it applies to every method
 * declared in that class. It is not inherited by overriding methods. {@code @AllowOnly({})}
 * allows no access at all.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface AllowOnly {

    Permission[] value();
}
