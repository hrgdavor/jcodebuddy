package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.DelegateFactory;
import dagger.internal.DoubleCheck;
import dagger.internal.Preconditions;
import dagger.internal.Provider;
import dagger.internal.SetFactory;
import java.util.Set;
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
public final class DaggerCycMbComponent {
  private DaggerCycMbComponent() {
  }

  public static Builder builder() {
    return new Builder();
  }

  public static CycMbComponent create() {
    return new Builder().build();
  }

  public static final class Builder {
    private CycMbModule cycMbModule;

    private Builder() {
    }

    public Builder cycMbModule(CycMbModule cycMbModule) {
      this.cycMbModule = Preconditions.checkNotNull(cycMbModule);
      return this;
    }

    public CycMbComponent build() {
      if (cycMbModule == null) {
        this.cycMbModule = new CycMbModule();
      }

      return new CycMbComponentImpl(cycMbModule);
    }
  }

  private static final class CycMbComponentImpl implements CycMbComponent {
    private Provider<HandlerA> handlerAProvider;

    private Provider<Tag> provideTagProvider;

    private Provider<HandlerB> handlerBProvider;

    private Provider<Set<String>> tagContribProvider;

    private Provider<Set<String>> setOfStringProvider;

    private CycMbComponentImpl(CycMbModule cycMbModuleParam) {
      initialize(cycMbModuleParam);

    }

    @SuppressWarnings("unchecked")
    private void initialize(final CycMbModule cycMbModuleParam) {
      this.handlerAProvider = new DelegateFactory<>();
      this.provideTagProvider = new DelegateFactory<>();
      this.handlerBProvider = DoubleCheck.provider(HandlerB_Factory.create(provideTagProvider));
      this.tagContribProvider = CycMbModule_TagContribFactory.create(handlerAProvider, handlerBProvider);
      this.setOfStringProvider = SetFactory.<String>builder(0, 1).addCollectionProvider(tagContribProvider).build();
      DelegateFactory.setDelegate(provideTagProvider, DoubleCheck.provider(CycMbModule_ProvideTagFactory.create(cycMbModuleParam, handlerAProvider, handlerBProvider, setOfStringProvider)));
      DelegateFactory.setDelegate(handlerAProvider, DoubleCheck.provider(HandlerA_Factory.create(provideTagProvider)));
    }

    @Override
    public HandlerA handlerA() {
      return handlerAProvider.get();
    }

    @Override
    public Tag tag() {
      return provideTagProvider.get();
    }
  }
}
