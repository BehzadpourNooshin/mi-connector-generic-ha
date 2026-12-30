// SPDX-License-Identifier: Apache-2.0
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;
public class Logo {
    public static void main(String[] args) throws Exception {
        for(int s:new int[]{32,80}) {
            BufferedImage img=new BufferedImage(s,s,BufferedImage.TYPE_INT_ARGB);
            Graphics2D g=img.createGraphics();
            g.scale(s/80d,s/80d);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(0x13476a)); g.fillRoundRect(0,0,80,80,20,20);
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(5,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));
            g.drawLine(18,40,34,40);g.drawLine(34,40,50,21);g.drawLine(34,40,50,59);
            g.drawLine(50,21,62,21);g.drawLine(50,59,62,59);g.fillOval(9,32,16,16);
            g.setColor(new Color(0x5be3be));g.fillOval(52,12,18,18);
            g.setColor(new Color(0xffbe53));g.fillOval(52,50,18,18);
            g.dispose();
            ImageIO.write(img,"gif",new File(args[0],s==32?"icon-small.gif":"icon-large.gif"));
        }
    }
}
