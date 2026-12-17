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
public final class CycModule_ProvideAlphaFactory implements Factory<Alpha> {
  private final CycModule module;

  private final Provider<AlphaImpl> implProvider;

  public CycModule_ProvideAlphaFactory(CycModule module, Provider<AlphaImpl> implProvider) {
    this.module = module;
    this.implProvider = implProvider;
  }

  @Override
  public Alpha get() {
    return provideAlpha(module, DoubleCheck.lazy(implProvider));
  }

  public static CycModule_ProvideAlphaFactory create(CycModule module, javax.inject.Provider<AlphaImpl> implProvider) {
    return new CycModule_ProvideAlphaFactory(module, Providers.asDaggerProvider(implProvider));
  }

  public static CycModule_ProvideAlphaFactory create(CycModule module, Provider<AlphaImpl> implProvider) {
    return new CycModule_ProvideAlphaFactory(module, implProvider);
  }

  public static Alpha provideAlpha(CycModule instance, Lazy<AlphaImpl> impl) {
    return Preconditions.checkNotNullFromProvides(instance.provideAlpha(impl));
  }
}
