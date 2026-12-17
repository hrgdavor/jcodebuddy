package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.Preconditions;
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
public final class DBModule_GreetFactory implements Factory<Greeting> {
  private final DBModule module;

  private final Provider<Dep> depProvider;

  public DBModule_GreetFactory(DBModule module, Provider<Dep> depProvider) {
    this.module = module;
    this.depProvider = depProvider;
  }

  @Override
  public Greeting get() {
    return greet(module, depProvider.get());
  }

  public static DBModule_GreetFactory create(DBModule module, javax.inject.Provider<Dep> depProvider) {
    return new DBModule_GreetFactory(module, Providers.asDaggerProvider(depProvider));
  }

  public static DBModule_GreetFactory create(DBModule module, Provider<Dep> depProvider) {
    return new DBModule_GreetFactory(module, depProvider);
  }

  public static Greeting greet(DBModule instance, Dep dep) {
    return Preconditions.checkNotNullFromProvides(instance.greet(dep));
  }
}
