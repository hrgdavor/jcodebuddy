package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
import javax.annotation.processing.Generated;

@ScopeMetadata
@QualifierMetadata
@DaggerGenerated
@Generated(
  value = "dagger.internal.codegen.ComponentProcessor",
  comments = "https://dagger.dev"
)
@SuppressWarnings({
  "unchecked",
  "rawtypes",
  "KotlinInternal",
  "KotlinInternalInJava",
  "cast",
  "deprecation",
  "nullness:initialization.field.uninitialized"
})
public final class Widget_Factory implements Factory<Widget> {
  @Override
  public Widget get() {
    return newInstance();
  }

  public static Widget_Factory create() {
    return InstanceHolder.INSTANCE;
  }

  public static Widget newInstance() {
    return new Widget();
  }

  private static final class InstanceHolder {
    static final Widget_Factory INSTANCE = new Widget_Factory();
  }
}
