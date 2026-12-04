package demo;

import java.lang.Long;
import java.lang.String;

public interface BaseVisitor {
  void visit(Long id, String name);
}
