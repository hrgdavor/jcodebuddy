package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.DelegateFactory;
import dagger.internal.DoubleCheck;
import dagger.internal.Preconditions;
import dagger.internal.Provider;
import javax.annotation.processing.Generated;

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
public final class DaggerCycComponent {
  private DaggerCycComponent() {
  }

  public static Builder builder() {
    return new Builder();
  }

  public static CycComponent create() {
    return new Builder().build();
  }

  public static final class Builder {
    private CycModule cycModule;

    private Builder() {
    }

    public Builder cycModule(CycModule cycModule) {
      this.cycModule = Preconditions.checkNotNull(cycModule);
      return this;
    }

    public CycComponent build() {
      if (cycModule == null) {
        this.cycModule = new CycModule();
      }

      return new CycComponentImpl(cycModule);
    }
  }

  private static final class CycComponentImpl implements CycComponent {
    private Provider<Alpha> provideAlphaProvider;

    private Provider<BetaImpl> betaImplProvider;

    private Provider<Beta> provideBetaProvider;

    private Provider<AlphaImpl> alphaImplProvider;

    private CycComponentImpl(CycModule cycModuleParam) {
      initialize(cycModuleParam);

    }

    @SuppressWarnings("unchecked")
    private void initialize(final CycModule cycModuleParam) {
      this.provideAlphaProvider = new DelegateFactory<>();
      this.betaImplProvider = DoubleCheck.provider(BetaImpl_Factory.create(provideAlphaProvider));
      this.provideBetaProvider = DoubleCheck.provider(CycModule_ProvideBetaFactory.create(cycModuleParam, betaImplProvider));
      this.alphaImplProvider = DoubleCheck.provider(AlphaImpl_Factory.create(provideBetaProvider));
      DelegateFactory.setDelegate(provideAlphaProvider, DoubleCheck.provider(CycModule_ProvideAlphaFactory.create(cycModuleParam, alphaImplProvider)));
    }

    @Override
    public Alpha alpha() {
      return provideAlphaProvider.get();
    }
  }
}
