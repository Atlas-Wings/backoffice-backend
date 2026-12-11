package ma.atlaswings.backoffice.permission;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The permission an endpoint needs ({@link PermissionInterceptor}). OWNER always passes; a
 * MANAGER needs one of {@link #value()}; FLEET never passes. On a method it replaces the class
 * one. Every back office endpoint has one (a test checks it).
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.METHOD, ElementType.TYPE })
public @interface RequiresPermission {

	/** Any one of these keys is enough. Empty with ownerOnly. */
	String[] value() default {};

	/** Only the OWNER (permissions editing, owner-only settings), whatever the keys. */
	boolean ownerOnly() default false;

}
