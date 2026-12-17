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
public final class RunnableModule_ShoutFactory implements Factory<String> {
  private final RunnableModule module;

  private final Provider<OrgContext> orgContextProvider;

  public RunnableModule_ShoutFactory(RunnableModule module, Provider<OrgContext> orgContextProvider) {
    this.module = module;
    this.orgContextProvider = orgContextProvider;
  }

  @Override
  public String get() {
    return shout(module, orgContextProvider.get());
  }

  public static RunnableModule_ShoutFactory create(RunnableModule module, javax.inject.Provider<OrgContext> orgContextProvider) {
    return new RunnableModule_ShoutFactory(module, Providers.asDaggerProvider(orgContextProvider));
  }

  public static RunnableModule_ShoutFactory create(RunnableModule module, Provider<OrgContext> orgContextProvider) {
    return new RunnableModule_ShoutFactory(module, orgContextProvider);
  }

  public static String shout(RunnableModule instance, OrgContext orgContext) {
    return Preconditions.checkNotNullFromProvides(instance.shout(orgContext));
  }
}
