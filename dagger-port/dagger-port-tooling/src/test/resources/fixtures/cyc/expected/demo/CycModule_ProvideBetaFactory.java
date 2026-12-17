package demo;

import dagger.Lazy;
import dagger.internal.DaggerGenerated;
import dagger.internal.DoubleCheck;
import dagger.internal.Factory;
import dagger.internal.Preconditions;
import dagger.internal.Provider;
import dagger.internal.Providers;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
import javax.annotation.processing.Generated;

@ScopeMetadata("javax.inject.Singleton")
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
public final class CycModule_ProvideBetaFactory implements Factory<Beta> {
  private final CycModule module;

  private final Provider<BetaImpl> implProvider;

  public CycModule_ProvideBetaFactory(CycModule module, Provider<BetaImpl> implProvider) {
    this.module = module;
    this.implProvider = implProvider;
  }

  @Override
  public Beta get() {
    return provideBeta(module, DoubleCheck.lazy(implProvider));
  }

  public static CycModule_ProvideBetaFactory create(CycModule module, javax.inject.Provider<BetaImpl> implProvider) {
    return new CycModule_ProvideBetaFactory(module, Providers.asDaggerProvider(implProvider));
  }

  public static CycModule_ProvideBetaFactory create(CycModule module, Provider<BetaImpl> implProvider) {
    return new CycModule_ProvideBetaFactory(module, implProvider);
  }

  public static Beta provideBeta(CycModule instance, Lazy<BetaImpl> impl) {
    return Preconditions.checkNotNullFromProvides(instance.provideBeta(impl));
  }
}
