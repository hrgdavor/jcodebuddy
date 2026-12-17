package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.Provider;
import dagger.internal.Providers;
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
  private final Provider<Dep> depProvider;

  public Widget_Factory(Provider<Dep> depProvider) {
    this.depProvider = depProvider;
  }

  @Override
  public Widget get() {
    return newInstance(depProvider.get());
  }

  public static Widget_Factory create(javax.inject.Provider<Dep> depProvider) {
    return new Widget_Factory(Providers.asDaggerProvider(depProvider));
  }

  public static Widget_Factory create(Provider<Dep> depProvider) {
    return new Widget_Factory(depProvider);
  }

  public static Widget newInstance(Dep dep) {
    return new Widget(dep);
  }
}
