package z.caAuth.reports;

import java.lang.reflect.Method;

public final class FlectoneApiCalls {
    private FlectoneApiCalls() {}

    public static Object invoke(Object object,String name,Object... arguments) throws Exception {
        Method best=null;
        int bestScore=Integer.MAX_VALUE;
        for(Method method:object.getClass().getMethods()) {
            if(!method.getName().equals(name) || method.getParameterCount()!=arguments.length || method.isBridge()) continue;
            Class<?>[] types=method.getParameterTypes();
            int score=0;
            boolean matches=true;
            for(int i=0;i<types.length;i++) {
                Class<?> type=boxed(types[i]);
                Object argument=arguments[i];
                if(argument==null) {
                    if(types[i].isPrimitive()) { matches=false; break; }
                    score+=type==Object.class?1000:50;
                } else if(!type.isInstance(argument)) { matches=false; break; }
                else if(type!=argument.getClass()) score+=type==Object.class?1000:10;
            }
            if(matches && score<bestScore) { best=method; bestScore=score; }
        }
        if(best==null) throw new NoSuchMethodException(object.getClass().getName()+"."+name);
        return best.invoke(object,arguments);
    }

    private static Class<?> boxed(Class<?> type) {
        if(type==int.class) return Integer.class;
        if(type==long.class) return Long.class;
        if(type==boolean.class) return Boolean.class;
        if(type==double.class) return Double.class;
        if(type==float.class) return Float.class;
        if(type==short.class) return Short.class;
        if(type==byte.class) return Byte.class;
        if(type==char.class) return Character.class;
        return type;
    }
}
