package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.Preconditions;
import dagger.internal.Provider;
import dagger.internal.Providers;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
import javax.annotation.processing.Generated;

@ScopeMetadata("javax.inject.Singleton")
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
public final class RunnableModule_OrgContextFactory implements Factory<OrgContext> {
  private final RunnableModule module;

  private final Provider<Long> orgIdProvider;

  public RunnableModule_OrgContextFactory(RunnableModule module, Provider<Long> orgIdProvider) {
    this.module = module;
    this.orgIdProvider = orgIdProvider;
  }

  @Override
  public OrgContext get() {
    return orgContext(module, orgIdProvider.get());
  }

  public static RunnableModule_OrgContextFactory create(RunnableModule module, javax.inject.Provider<Long> orgIdProvider) {
    return new RunnableModule_OrgContextFactory(module, Providers.asDaggerProvider(orgIdProvider));
  }

  public static RunnableModule_OrgContextFactory create(RunnableModule module, Provider<Long> orgIdProvider) {
    return new RunnableModule_OrgContextFactory(module, orgIdProvider);
  }

  public static OrgContext orgContext(RunnableModule instance, Long orgId) {
    return Preconditions.checkNotNullFromProvides(instance.orgContext(orgId));
  }
}
