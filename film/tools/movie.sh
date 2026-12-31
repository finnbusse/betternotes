# movie.sh <folder of frames> <fps> <first frame number> <out.mp4> [sound.wav] [offset of the sound in s]
d=$1; f=$2; n=$3; o=$4; s=$5; ss=${6:-0}
ffmpeg -v error -y -framerate $f -start_number $n -i $d/%05d.jpg ${s:+-ss $ss -i $s} -c:v libx264 -preset medium -crf 16 -pix_fmt yuv420p -colorspace bt709 -color_primaries bt709 -color_trc bt709 -vf "scale=out_color_matrix=bt709:out_range=tv" ${s:+-c:a aac -b:a 320k -shortest} -movflags +faststart $o; ls -la $o
