package studio.veyra.app;
import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;
import android.graphics.Color;
import android.view.Gravity;

public final class MainActivity extends Activity {
    private static native String nativeCoreStatus();
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        TextView view = new TextView(this);
        view.setGravity(Gravity.CENTER);
        view.setTextSize(22);
        view.setTextColor(Color.WHITE);
        view.setBackgroundColor(0xff14151c);
        try {
            System.loadLibrary("veyra_android");
            view.setText("Veyra Studio\n\n" + nativeCoreStatus());
        } catch (LinkageError e) {
            view.setText("Veyra Studio\nNative core unavailable");
        }
        setContentView(view);
    }
}
