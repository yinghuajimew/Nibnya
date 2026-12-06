package yhjmew.nibnya.util;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;

import java.lang.reflect.Constructor;

/**
 * 接管 View 创建的工厂（U7，2026-12-06）。
 *
 * ## 为什么用 Java 而不是 Kotlin
 * Kotlin 编译器在这个项目里对 {@link LayoutInflater.Factory2} 的
 * 两个重载解析不出可 override 的方法（报「Potential signatures for
 * overriding:」后面是空的），换全限定名/重写都没用。
 * 用 Java 实现同一个接口没有任何障碍 —— 这是一个纯机械的接口实现，
 * 放在 Java 里不影响项目其余部分。
 *
 * ## 为什么必须自己反射创建
 * {@code onCreateView} 返回 null 只是「交给系统默认创建」，
 * 那时拿不到实例、也就设不了字体。要真正接管，
 * 必须自己把 View 建出来（与 AppCompat 的做法一致）。
 *
 * 建不出来就返回 null，让系统走默认路径 —— 宁可字体不生效，
 * 也不能因为一个字体功能把界面搞崩。
 */
public class FontFactory implements LayoutInflater.Factory2 {

    /** 系统 View 的包名前缀，用于补全不带包名的类名。 */
    private static final String[] PREFIXES = {
            "android.widget.", "android.view.", "android.webkit.",
    };

    @Override
    public View onCreateView(View parent, String name, Context context, AttributeSet attrs) {
        return createView(name, context, attrs);
    }

    @Override
    public View onCreateView(String name, Context context, AttributeSet attrs) {
        return createView(name, context, attrs);
    }

    private View createView(String name, Context context, AttributeSet attrs) {
        /*
         * 跟随系统字体时直接放手（2026-12-06）。
         *
         * 反射建 View 比系统默认路径慢得多 —— 每个控件多一次
         * 类查找 + 构造器反射调用。列表滚动、弹窗打开都会受影响。
         * 绝大多数用户不换字体，不该为这个功能付性能代价。
         */
        try {
            if (!AppFont.INSTANCE.isActive(context)) return null;
        } catch (Throwable ignored) {
            return null;
        }

        View view = null;

        try {
            if (name.indexOf('.') >= 0) {
                // 带包名：自定义 View 或完整类名
                view = instantiate(context, name, attrs);
            } else {
                // 不带包名：只有 android.widget.* 这类系统控件才可能
                for (String prefix : PREFIXES) {
                    view = instantiate(context, prefix + name, attrs);
                    if (view != null) break;
                }
            }
        } catch (Throwable ignored) {
            view = null;
        }

        if (view == null) return null;

        try {
            AppFont.INSTANCE.apply(view);
        } catch (Throwable ignored) {
            // 设字体失败不影响 View 本身可用
        }
        return view;
    }

    /**
     * 用反射调 View 的构造器。
     *
     * 先试 (Context, AttributeSet)，再退回 (Context)；
     * 都失败返回 null，调用方退回系统默认创建。
     */
    private View instantiate(Context context, String className, AttributeSet attrs) {
        ClassLoader loader = context.getClassLoader();
        if (loader == null) return null;

        try {
            Class<?> clazz = loader.loadClass(className);
            Constructor<?> ctor = clazz.getConstructor(Context.class, AttributeSet.class);
            Object obj = ctor.newInstance(context, attrs);
            if (obj instanceof View) return (View) obj;
        } catch (Throwable ignored) {
            // 继续试下一个签名
        }

        try {
            Class<?> clazz = loader.loadClass(className);
            Constructor<?> ctor = clazz.getConstructor(Context.class);
            Object obj = ctor.newInstance(context);
            if (obj instanceof View) return (View) obj;
        } catch (Throwable ignored) {
            return null;
        }

        return null;
    }
}
