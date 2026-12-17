package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.Provider;
import dagger.internal.Providers;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
import javax.annotation.processing.Generated;

@ScopeMetadata
@QualifierMetadata("javax.inject.Named")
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
public final class NamedThing_Factory implements Factory<NamedThing> {
  private final Provider<String> nameProvider;

  public NamedThing_Factory(Provider<String> nameProvider) {
    this.nameProvider = nameProvider;
  }

  @Override
  public NamedThing get() {
    return newInstance(nameProvider.get());
  }

  public static NamedThing_Factory create(javax.inject.Provider<String> nameProvider) {
    return new NamedThing_Factory(Providers.asDaggerProvider(nameProvider));
  }

  public static NamedThing_Factory create(Provider<String> nameProvider) {
    return new NamedThing_Factory(nameProvider);
  }

  public static NamedThing newInstance(String name) {
    return new NamedThing(name);
  }
}
