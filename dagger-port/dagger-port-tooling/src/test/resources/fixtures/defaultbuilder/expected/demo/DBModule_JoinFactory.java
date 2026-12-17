package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.Preconditions;
import dagger.internal.Provider;
import dagger.internal.Providers;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
import java.util.Set;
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
public final class DBModule_JoinFactory implements Factory<String> {
  private final DBModule module;

  private final Provider<Set<String>> tagsProvider;

  public DBModule_JoinFactory(DBModule module, Provider<Set<String>> tagsProvider) {
    this.module = module;
    this.tagsProvider = tagsProvider;
  }

  @Override
  public String get() {
    return join(module, tagsProvider.get());
  }

  public static DBModule_JoinFactory create(DBModule module, javax.inject.Provider<Set<String>> tagsProvider) {
    return new DBModule_JoinFactory(module, Providers.asDaggerProvider(tagsProvider));
  }

  public static DBModule_JoinFactory create(DBModule module, Provider<Set<String>> tagsProvider) {
    return new DBModule_JoinFactory(module, tagsProvider);
  }

  public static String join(DBModule instance, Set<String> tags) {
    return Preconditions.checkNotNullFromProvides(instance.join(tags));
  }
}
