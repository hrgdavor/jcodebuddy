package demo;

import com.google.common.collect.ImmutableSet;
import dagger.internal.DaggerGenerated;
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
public final class DaggerDBComponent {
  private DaggerDBComponent() {
  }

  public static Builder builder() {
    return new Builder();
  }

  public static DBComponent create() {
    return new Builder().build();
  }

  public static final class Builder {
    private DBModule dBModule;

    private Builder() {
    }

    public Builder dBModule(DBModule dBModule) {
      this.dBModule = Preconditions.checkNotNull(dBModule);
      return this;
    }

    public DBComponent build() {
      if (dBModule == null) {
        this.dBModule = new DBModule();
      }

      return new DBComponentImpl(dBModule);
    }
  }

  private static final class DBComponentImpl implements DBComponent {
    private final DBModule dBModule;

    private Provider<Set<String>> tagSetProvider;

    private Provider<Set<String>> setOfStringProvider;

    private Provider<String> joinProvider;

    private Provider<Dep> depProvider;

    private Provider<Widget> widgetProvider;

    private DBComponentImpl(DBModule dBModuleParam) {
      this.dBModule = dBModuleParam;
      initialize(dBModuleParam);

    }

    private Set<String> tagSet() {
      return DBModule_TagSetFactory.tagSet();
    }

    private Dep dep() {
      return new Dep();
    }

    private Greeting greet() {
      return DBModule_GreetFactory.greet(dBModule, dep());
    }

    @SuppressWarnings("unchecked")
    private void initialize(final DBModule dBModuleParam) {
      this.tagSetProvider = DBModule_TagSetFactory.create();
      this.setOfStringProvider = SetFactory.<String>builder(0, 1).addCollectionProvider(tagSetProvider).build();
      this.joinProvider = DBModule_JoinFactory.create(dBModuleParam, setOfStringProvider);
      this.depProvider = Dep_Factory.create();
      this.widgetProvider = Widget_Factory.create(depProvider);
    }

    @Override
    public String join() {
      return DBModule_JoinFactory.join(dBModule, setOfStringProvider.get());
    }

    @Override
    public Set<String> tags() {
      return ImmutableSet.<String>copyOf(tagSet());
    }

    @Override
    public Set<Greeting> greetings() {
      return ImmutableSet.<Greeting>of(greet());
    }

    @Override
    public Widget widget() {
      return widgetProvider.get();
    }
  }
}
