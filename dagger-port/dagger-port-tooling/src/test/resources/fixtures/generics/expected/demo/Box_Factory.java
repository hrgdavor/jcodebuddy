package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.Provider;
import dagger.internal.Providers;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
import javax.annotation.processing.Generated;
import other.Handle;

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
public final class Box_Factory<T extends Handle> implements Factory<Box<T>> {
  private final Provider<Widget> widgetProvider;

  public Box_Factory(Provider<Widget> widgetProvider) {
    this.widgetProvider = widgetProvider;
  }

  @Override
  public Box<T> get() {
    return newInstance(widgetProvider.get());
  }

  public static <T extends Handle> Box_Factory<T> create(javax.inject.Provider<Widget> widgetProvider) {
    return new Box_Factory<T>(Providers.asDaggerProvider(widgetProvider));
  }

  public static <T extends Handle> Box_Factory<T> create(Provider<Widget> widgetProvider) {
    return new Box_Factory<T>(widgetProvider);
  }

  public static <T extends Handle> Box<T> newInstance(Widget widget) {
    return new Box<T>(widget);
  }
}
